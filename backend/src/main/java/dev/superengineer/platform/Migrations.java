package dev.superengineer.platform;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Runs the application's migrations, which are SQL written by whoever builds the application.
 *
 * <p>Always on a new connection that logs in as {@code app_builder}. Never run this SQL on the application's own
 * connection, and never by switching role on a stronger one: the SQL could switch back.
 */
@Component
class Migrations {

    /** The SQL failed or is not allowed. Nothing was changed. */
    static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    record Change(String change, String kind, String name, String before, String after) {}

    record RowCount(String table, Long before, Long after) {}

    record Report(List<String> dataLoss, List<Change> changes, List<RowCount> rows) {}

    private record Snapshot(Map<List<String>, String> objects, Map<String, Long> rows) {}

    private static final int SECONDS = 30;

    // Primary keys and foreign keys as column names. 'single': at most one row can point at each target row.
    private static final String KEYS = """
            select r.relname as from_table, k.conname as name, k.contype = 'p' as primary_key,
                   f.relname as to_table,
                   array(select a.attname::text from pg_catalog.unnest(k.conkey) with ordinality as n(num, i)
                         join pg_catalog.pg_attribute a on a.attrelid = r.oid and a.attnum = n.num order by n.i)
                   as from_columns,
                   array(select a.attname::text from pg_catalog.unnest(k.confkey) with ordinality as n(num, i)
                         join pg_catalog.pg_attribute a on a.attrelid = f.oid and a.attnum = n.num order by n.i)
                   as to_columns,
                   exists (select 1 from pg_catalog.pg_attribute a
                           where a.attrelid = r.oid and a.attnum = any (k.conkey) and not a.attnotnull) as optional,
                   exists (select 1 from pg_catalog.pg_index x
                           where x.indrelid = r.oid and x.indisunique and x.indpred is null
                             and x.indexprs is null
                             and (select pg_catalog.bool_and(c = any (k.conkey))
                                  from pg_catalog.unnest((x.indkey::int2[])[0:x.indnkeyatts - 1]) c)) as single
            from pg_catalog.pg_constraint k
            join pg_catalog.pg_class r on r.oid = k.conrelid
            join pg_catalog.pg_namespace s on s.oid = r.relnamespace and s.nspname = 'app'
            left join pg_catalog.pg_class f on f.oid = k.confrelid
            where k.contype in ('p', 'f')
            order by r.relname, k.conname""";

    // Everything is named with its schema: a migration could make a temporary table that hides a catalog.
    private static final String OBJECTS = """
            with space as (select oid from pg_catalog.pg_namespace where nspname = 'app'),
            relation as (select c.* from pg_catalog.pg_class c where c.relnamespace = (select oid from space)),
            found (kind, name, definition, position) as (
            select case when relkind in ('v', 'm') then 'view' else 'table' end as kind, relname::text as name,
                   case when relkind in ('v', 'm') then pg_catalog.pg_get_viewdef(oid) else '' end as definition, 0 as position
            from relation where relkind in ('r', 'p', 'v', 'm', 'f')
            union all
            select 'column', r.relname || '.' || a.attname,
                   pg_catalog.format_type(a.atttypid, a.atttypmod)
                   || case when a.attnotnull then ' not null' else '' end
                   || case when a.attidentity <> '' then ' identity'
                           else coalesce(' default ' || pg_catalog.pg_get_expr(d.adbin, d.adrelid), '') end,
                   a.attnum
            from relation r
            join pg_catalog.pg_attribute a on a.attrelid = r.oid and a.attnum > 0 and not a.attisdropped
            left join pg_catalog.pg_attrdef d on d.adrelid = r.oid and d.adnum = a.attnum
            where r.relkind in ('r', 'p', 'f')
            union all
            select 'constraint', r.relname || '.' || k.conname, pg_catalog.pg_get_constraintdef(k.oid), 0
            from relation r join pg_catalog.pg_constraint k on k.conrelid = r.oid
            union all
            select 'index', r.relname || '.' || i.relname, pg_catalog.pg_get_indexdef(x.indexrelid), 0
            from relation r
            join pg_catalog.pg_index x on x.indrelid = r.oid
            join pg_catalog.pg_class i on i.oid = x.indexrelid
            where not exists (select 1 from pg_catalog.pg_constraint k
                              where k.conindid = x.indexrelid and k.conrelid = r.oid)
            union all
            select 'trigger', r.relname || '.' || t.tgname,
                   pg_catalog.pg_get_triggerdef(t.oid) || case when t.tgenabled = 'D' then ' (disabled)' else '' end, 0
            from relation r join pg_catalog.pg_trigger t on t.tgrelid = r.oid and not t.tgisinternal
            union all
            select 'function', p.proname || '(' || pg_catalog.pg_get_function_identity_arguments(p.oid) || ')',
                   case when p.prokind in ('f', 'p') then pg_catalog.pg_get_functiondef(p.oid) else '' end, 0
            from pg_catalog.pg_proc p where p.pronamespace = (select oid from space)
            union all
            select 'sequence', r.relname, '', 0 from relation r
            where r.relkind = 'S' and not exists (select 1 from pg_catalog.pg_depend d
                  where d.objid = r.oid and d.deptype in ('a', 'i'))
            union all
            select 'type', t.typname, case t.typtype
                       when 'e' then (select 'enum ' || string_agg(e.enumlabel, ', ' order by e.enumsortorder)
                                      from pg_catalog.pg_enum e where e.enumtypid = t.oid)
                       else 'domain ' || pg_catalog.format_type(t.typbasetype, t.typtypmod) end, 0
            from pg_catalog.pg_type t where t.typnamespace = (select oid from space) and t.typtype in ('e', 'd')
            )
            select kind, name, definition from found
            order by kind, pg_catalog.split_part(name::text, '.', 1), position, name""";

    private final String url;

    Migrations(@Value("${spring.datasource.url}") String url) {
        this.url = url;
    }

    /** The application's tables and other objects as they are now. */
    Map<String, Object> schema() {
        try (Connection connection = connect()) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            limit(connection);
            Snapshot snapshot = snapshot(connection);
            Map<String, Map<String, Object>> tables = new LinkedHashMap<>();
            snapshot.rows().forEach((name, rows) -> {
                Map<String, Object> table = new LinkedHashMap<>();
                table.put("name", name);
                table.put("rows", rows);
                table.put("primaryKey", List.of());
                for (String part : List.of("columns", "constraints", "indexes", "triggers")) {
                    table.put(part, new ArrayList<Map<String, String>>());
                }
                tables.put(name, table);
            });
            List<Map<String, String>> others = new ArrayList<>();
            snapshot.objects().forEach((key, definition) -> {
                String kind = key.get(0);
                String name = key.get(1);
                if (kind.equals("table")) {
                    return;
                }
                int dot = name.indexOf('.');
                Map<String, Object> table = List.of("column", "constraint", "index", "trigger").contains(kind) && dot > 0
                        ? tables.get(name.substring(0, dot)) : null;
                if (table == null) {
                    others.add(Map.of("kind", kind, "name", name, "definition", definition));
                } else {
                    @SuppressWarnings("unchecked")
                    List<Map<String, String>> part = (List<Map<String, String>>) table.get(
                            kind.equals("index") ? "indexes" : kind + "s");
                    part.add(Map.of("name", name.substring(dot + 1), "definition", definition));
                }
            });
            List<Map<String, Object>> relations = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet key = statement.executeQuery(KEYS)) {
                while (key.next()) {
                    List<String> from = names(key, "from_columns");
                    if (key.getBoolean("primary_key")) {
                        tables.get(key.getString("from_table")).put("primaryKey", from);
                    } else {
                        relations.add(Map.of("name", key.getString("name"),
                                "from", key.getString("from_table"), "fromColumns", from,
                                "to", key.getString("to_table"), "toColumns", names(key, "to_columns"),
                                "optional", key.getBoolean("optional"), "single", key.getBoolean("single")));
                    }
                }
            }
            return Map.of("tables", tables.values(), "relations", relations, "others", others);
        } catch (SQLException e) {
            throw new Refused(message(e));
        }
    }

    private static List<String> names(ResultSet row, String column) throws SQLException {
        return List.of((String[]) row.getArray(column).getArray());
    }

    /** Runs the SQL, says what it would change, and undoes everything. */
    Report check(String script) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                return run(connection, script);
            } finally {
                connection.rollback();
            }
        } catch (SQLException e) {
            throw new Refused(message(e));
        }
    }

    /** Runs the SQL and records it, both or neither. */
    Map<String, Object> apply(String name, String script, String note, String dataModel, int dataModelVersion) {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                try (Statement statement = connection.createStatement()) {
                    limit(connection);
                    // So two migrations cannot take the same number.
                    statement.execute("select pg_catalog.pg_advisory_xact_lock(7261001)");
                }
                try (PreparedStatement same = connection.prepareStatement(
                        "select number from public.adm_migration where name = ?")) {
                    same.setString(1, name);
                    try (ResultSet found = same.executeQuery()) {
                        if (found.next()) {
                            throw new Refused("a migration called '" + name + "' was already applied, as number "
                                    + found.getInt(1));
                        }
                    }
                }
                Report report = run(connection, script);
                int number;
                try (PreparedStatement insert = connection.prepareStatement("""
                        insert into public.adm_migration (number, name, script, note, data_model, data_model_version)
                        select coalesce(max(number), 0) + 1, ?, ?, ?, ?, ? from public.adm_migration
                        returning number""")) {
                    insert.setString(1, name);
                    insert.setString(2, script);
                    insert.setString(3, note);
                    insert.setString(4, dataModel);
                    insert.setInt(5, dataModelVersion);
                    try (ResultSet saved = insert.executeQuery()) {
                        saved.next();
                        number = saved.getInt(1);
                    }
                }
                connection.commit();
                return Map.of("number", number, "name", name, "report", report);
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new Refused(message(e));
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, "app_builder", "");
    }

    private static void limit(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("set local statement_timeout = '" + SECONDS + "s'");
            statement.execute("set local lock_timeout = '5s'");
        }
    }

    private Report run(Connection connection, String script) throws SQLException {
        limit(connection);
        Snapshot before = snapshot(connection);
        try (PreparedStatement run = connection.prepareStatement("select public.run_migration(?)")) {
            // The SQL can raise the limits set above; this one it cannot.
            run.setQueryTimeout(SECONDS + 5);
            run.setString(1, script);
            run.execute();
        }
        try (Statement statement = connection.createStatement()) {
            // Checks that would only happen at commit happen now, so that check() sees them.
            statement.execute("set constraints all immediate");
        }
        limit(connection);
        return compare(before, snapshot(connection));
    }

    private static Snapshot snapshot(Connection connection) throws SQLException {
        Map<List<String>, String> objects = new LinkedHashMap<>();
        Map<String, Long> rows = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement()) {
            // How definitions are written out depends on this, and a migration may have changed it.
            statement.execute("set local search_path = app");
            try (ResultSet found = statement.executeQuery(OBJECTS)) {
                while (found.next()) {
                    objects.put(List.of(found.getString("kind"), found.getString("name")),
                            Objects.toString(found.getString("definition"), ""));
                }
            }
            for (List<String> key : objects.keySet()) {
                if (key.get(0).equals("table")) {
                    try (ResultSet count = statement.executeQuery(
                            "select pg_catalog.count(*) from app.\"" + key.get(1).replace("\"", "\"\"") + "\"")) {
                        count.next();
                        rows.put(key.get(1), count.getLong(1));
                    }
                }
            }
        }
        return new Snapshot(objects, rows);
    }

    private static Report compare(Snapshot before, Snapshot after) {
        List<Change> changes = new ArrayList<>();
        List<String> loss = new ArrayList<>();
        before.objects().forEach((key, was) -> {
            String kind = key.get(0);
            String name = key.get(1);
            String now = after.objects().get(key);
            if (now == null) {
                changes.add(new Change("removed", kind, name, was, null));
            } else if (!now.equals(was)) {
                changes.add(new Change("changed", kind, name, was, now));
            }
            if (kind.equals("table") && now == null && before.rows().get(name) > 0) {
                loss.add("table " + name + " is removed or renamed and has " + before.rows().get(name) + " rows");
            }
            if (kind.equals("column") && (now == null || !now.equals(was))) {
                String table = name.substring(0, name.indexOf('.'));
                if (after.rows().containsKey(table) && before.rows().getOrDefault(table, 0L) > 0) {
                    loss.add(now == null ? "column " + name + " is removed or renamed and its table has rows"
                            : "column " + name + " changes and its table has rows; check the values survive");
                }
            }
        });
        after.objects().forEach((key, now) -> {
            if (!before.objects().containsKey(key)) {
                changes.add(new Change("added", key.get(0), key.get(1), null, now));
            }
        });
        List<RowCount> rows = new ArrayList<>();
        before.rows().forEach((table, was) -> {
            Long now = after.rows().get(table);
            if (!was.equals(now)) {
                rows.add(new RowCount(table, was, now));
                if (now != null && now < was) {
                    loss.add("table " + table + " goes from " + was + " to " + now + " rows");
                }
            }
        });
        after.rows().forEach((table, now) -> {
            if (!before.rows().containsKey(table) && now > 0) {
                rows.add(new RowCount(table, null, now));
            }
        });
        return new Report(loss, changes, rows);
    }

    private static String message(SQLException e) {
        ServerErrorMessage server = e instanceof PSQLException postgres ? postgres.getServerErrorMessage() : null;
        if (server == null) {
            return e.getMessage();
        }
        StringBuilder text = new StringBuilder(server.getMessage());
        if (server.getDetail() != null) {
            text.append(". ").append(server.getDetail());
        }
        if (server.getHint() != null) {
            text.append(". Hint: ").append(server.getHint());
        }
        return text.toString();
    }
}
