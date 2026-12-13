package dev.superengineer.platform;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What a box holds, counted: the manifest of an export, and the summary the admin app shows before one. Everything
 * is read in one read-only transaction, so the numbers belong together. Table names are from the platform
 * migrations (docs/box-migration.md).
 */
@Component
class BoxManifest {

    static final int FORMAT = 1;

    private final DataSource dataSource;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    BoxManifest(DataSource dataSource, JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    /** The manifest as of now, without a dump to go with it. */
    Map<String, Object> read() {
        return transaction.execute(status -> build(jdbc));
    }

    /**
     * A read-only snapshot of the database that stays open, so that pg_dump can read the very same one and the
     * manifest describes exactly what is in the dump. Close it after pg_dump has finished.
     */
    Snapshot open() throws SQLException {
        Connection connection = dataSource.getConnection();
        try {
            connection.setAutoCommit(false);
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            JdbcTemplate own = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            String id = own.queryForObject("select pg_export_snapshot()", String.class);
            return new Snapshot(connection, id, build(own));
        } catch (RuntimeException e) {
            connection.close();
            throw e;
        }
    }

    /** The manifest of another database, on a connection the caller opened. For checking a restored copy. */
    static Map<String, Object> of(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        connection.setReadOnly(true);
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        try {
            return build(new JdbcTemplate(new SingleConnectionDataSource(connection, true)));
        } finally {
            connection.rollback();
        }
    }

    record Snapshot(Connection connection, String id, Map<String, Object> manifest) implements AutoCloseable {
        @Override
        public void close() throws SQLException {
            try {
                connection.rollback();
            } finally {
                connection.close();
            }
        }
    }

    private static Map<String, Object> build(JdbcTemplate jdbc) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("format", FORMAT);
        manifest.put("createdAt", Instant.now().toString());
        manifest.put("postgresMajor", jdbc.queryForObject(
                "select current_setting('server_version_num')::int / 10000", Integer.class));
        // The newest one that worked: a failed migration stays in the history with success = false.
        manifest.put("platformMigration", jdbc.query("""
                select version from platform_schema_history where success and version is not null
                order by installed_rank desc limit 1""", (rs, row) -> rs.getString(1)).stream().findFirst()
                .orElse(null));

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("requirements", count(jdbc, "select count(*) from req_item"));
        counts.put("links", count(jdbc, "select count(*) from req_link"));
        counts.put("modules", count(jdbc, "select count(*) from module"));
        counts.put("users", count(jdbc, "select count(*) from sec_user where not test_user"));
        counts.put("activeAdmins", count(jdbc, """
                select count(*) from sec_user u where u.active and not u.test_user
                and exists (select from sec_user_role r where r.user_id = u.id and r.role = 'ADMIN')"""));
        counts.put("processVersions", count(jdbc, "select count(*) from adm_definition where type = 'bpmn'"));
        counts.put("serviceVersions", count(jdbc, "select count(*) from adm_service_version"));
        counts.put("screenVersions", count(jdbc, "select count(*) from adm_screen_version"));
        counts.put("migrations", count(jdbc, "select count(*) from adm_migration"));
        Map<String, Object> appTables = new LinkedHashMap<>();
        for (String table : jdbc.queryForList(
                "select tablename from pg_tables where schemaname = 'app' order by tablename", String.class)) {
            appTables.put(table, count(jdbc, "select count(*) from app.\"" + table.replace("\"", "\"\"") + "\""));
        }
        counts.put("appTables", appTables);
        manifest.put("counts", counts);

        manifest.put("services", jdbc.query("""
                select name, live_version from adm_service where live_version is not null order by name""",
                (rs, row) -> Map.of("name", rs.getString(1), "version", rs.getInt(2))));
        manifest.put("processes", jdbc.query("""
                select name, max(version) from adm_definition where type = 'bpmn' group by name order by name""",
                (rs, row) -> Map.of("name", rs.getString(1), "version", rs.getInt(2))));
        return manifest;
    }

    private static long count(JdbcTemplate jdbc, String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
