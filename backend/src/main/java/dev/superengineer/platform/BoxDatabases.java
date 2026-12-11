package dev.superengineer.platform;

import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The databases an import works with, all on the server that {@code spring.datasource.url} names and nowhere else:
 * the live one, the staged copy ({@code <live>_import}) and the kept ones ({@code <live>_before_<time>}). Connects
 * as the platform user (spring.flyway.user), which creates, renames and drops databases; for that it connects to
 * the maintenance database {@code postgres}, because a database cannot be renamed from inside itself.
 */
@Component
class BoxDatabases {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Pattern SAFE = Pattern.compile("[a-z_][a-z0-9_]{0,40}");

    /** A kept database: its name, when it was replaced (from the name, UTC) and its size on disk. */
    record Previous(String name, Instant replacedAt, long bytes) {}

    private final String url;
    private final String user;
    private final String password;
    private final URI uri;
    private final String live;

    BoxDatabases(@Value("${spring.datasource.url}") String url, @Value("${spring.flyway.user}") String user,
            @Value("${spring.flyway.password:}") String password) {
        this.url = url;
        this.user = user;
        this.password = password;
        this.uri = URI.create(url.substring("jdbc:".length()));
        this.live = uri.getPath().substring(1);
        // The names are put into SQL as identifiers; refuse anything unusual rather than quote it. Only an import
        // refuses: the application itself starts as before.
        this.usable = SAFE.matcher(live).matches();
    }

    private final boolean usable;

    String live() {
        return live;
    }

    String staged() {
        return live + "_import";
    }

    String host() {
        return uri.getHost();
    }

    int port() {
        return uri.getPort() > 0 ? uri.getPort() : 5432;
    }

    String user() {
        return user;
    }

    String password() {
        return password;
    }

    /** Where it runs, for the log: no password. */
    String describe() {
        return host() + ":" + port() + " database " + live;
    }

    String urlOf(String database) {
        String query = uri.getRawQuery();
        return "jdbc:postgresql://" + host() + ":" + port() + "/" + database + (query == null ? "" : "?" + query);
    }

    Connection connect(String database) throws SQLException {
        return DriverManager.getConnection(urlOf(database), user, password);
    }

    /** The maintenance connection, for create, drop and rename. */
    Connection admin() throws SQLException {
        if (!usable) {
            throw new SQLException("the database name in spring.datasource.url ('" + live
                    + "') is not one an import can work with: lower case letters, digits and _ only");
        }
        Connection connection = connect("postgres");
        connection.setAutoCommit(true);
        return connection;
    }

    String newPreviousName() {
        return live + "_before_" + STAMP.format(LocalDateTime.now(ZoneOffset.UTC));
    }

    boolean exists(Connection admin, String database) throws SQLException {
        try (var statement = admin.prepareStatement("select 1 from pg_database where datname = ?")) {
            statement.setString(1, database);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    long oid(Connection admin, String database) throws SQLException {
        try (var statement = admin.prepareStatement("select oid::bigint from pg_database where datname = ?")) {
            statement.setString(1, database);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : -1;
            }
        }
    }

    /** Kept databases, newest first. */
    List<Previous> previous(Connection admin) throws SQLException {
        Pattern name = Pattern.compile(Pattern.quote(live) + "_before_(\\d{14})");
        List<Previous> found = new ArrayList<>();
        try (Statement statement = admin.createStatement();
                ResultSet rows = statement.executeQuery(
                        "select datname, pg_database_size(oid) from pg_database where datallowconn")) {
            while (rows.next()) {
                Matcher match = name.matcher(rows.getString(1));
                if (match.matches()) {
                    found.add(new Previous(rows.getString(1),
                            LocalDateTime.parse(match.group(1), STAMP).toInstant(ZoneOffset.UTC), rows.getLong(2)));
                }
            }
        }
        found.sort((a, b) -> b.name().compareTo(a.name()));
        return found;
    }

    long size(Connection admin, String database) throws SQLException {
        try (var statement = admin.prepareStatement("select pg_database_size(?::name)")) {
            statement.setString(1, database);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0;
            }
        }
    }

    /** Drops it with whoever is still connected. Never the live database. */
    void drop(Connection admin, String database) throws SQLException {
        if (!database.equals(staged()) && !database.matches(Pattern.quote(live) + "_before_\\d{14}")) {
            throw new IllegalArgumentException("refusing to drop " + database);
        }
        try (Statement statement = admin.createStatement()) {
            statement.execute("drop database if exists \"" + database + "\" with (force)");
        }
    }

    void create(Connection admin, String database) throws SQLException {
        if (!database.equals(staged())) {
            throw new IllegalArgumentException("refusing to create " + database);
        }
        try (Statement statement = admin.createStatement()) {
            statement.execute("create database \"" + database + "\"");
        }
    }

    /** The configured URL, as text for the check to compare with. */
    String url() {
        return url;
    }
}
