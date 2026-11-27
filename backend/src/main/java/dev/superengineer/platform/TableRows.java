package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the rows of the application's tables, a page at a time. Only tables of schema {@code app}: the platform's
 * own, which hold password hashes, cannot be named. Values are answered as text, so that money and large numbers
 * stay exact.
 */
@Component
class TableRows {

    static final int PAGE = 100;
    private static final int MAX_VALUE = 2000;

    record Page(List<String> columns, List<List<String>> rows, long total, long offset, int limit) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    TableRows(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setReadOnly(true);
    }

    Page read(String table, String sort, boolean descending, String search, long offset) {
        if (offset < 0) {
            throw bad("offset cannot be negative");
        }
        return transaction.execute(status -> {
            jdbc.execute("set transaction read only");
            jdbc.execute("set local statement_timeout = '10s'");
            // A name reaches the SQL only after it is found in the catalog, and quoted.
            Long id = jdbc.queryForList("""
                    select c.oid::bigint from pg_catalog.pg_class c
                    where c.relnamespace = 'app'::regnamespace and c.relkind in ('r', 'p') and c.relname = ?""",
                    Long.class, table).stream().findFirst()
                    .orElseThrow(() -> notFound("no table called '" + table + "'"));
            List<String> columns = jdbc.queryForList("""
                    select attname from pg_catalog.pg_attribute
                    where attrelid = ?::bigint::oid and attnum > 0 and not attisdropped order by attnum""",
                    String.class, id);
            List<String> key = jdbc.queryForList("""
                    select a.attname from pg_catalog.pg_index x
                    cross join lateral unnest(x.indkey) with ordinality as k (attnum, position)
                    join pg_catalog.pg_attribute a on a.attrelid = x.indrelid and a.attnum = k.attnum
                    where x.indrelid = ?::bigint::oid and x.indisprimary order by k.position""",
                    String.class, id);
            if (sort != null && !columns.contains(sort)) {
                throw bad("no column called '" + sort + "'");
            }

            String from = " from app." + quote(table) + " t";
            List<Object> values = new ArrayList<>();
            if (search != null && !search.isBlank() && !columns.isEmpty()) {
                String pattern = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                from += columns.stream().map(column -> "t." + quote(column) + "::text ilike ?")
                        .collect(Collectors.joining(" or ", " where ", ""));
                columns.forEach(column -> values.add(pattern));
            }
            long total = jdbc.queryForObject("select count(*)" + from, Long.class, values.toArray());

            // The primary key, or else the row's place, keeps the pages from overlapping.
            List<String> order = new ArrayList<>();
            if (sort != null) {
                order.add("t." + quote(sort) + (descending ? " desc" : ""));
            }
            key.forEach(column -> order.add("t." + quote(column)));
            if (key.isEmpty()) {
                order.add("t.ctid");
            }
            String select = columns.stream().map(column -> "left(t." + quote(column) + "::text, " + MAX_VALUE + ")")
                    .collect(Collectors.joining(", ", "select ", ""));
            values.add(PAGE);
            values.add(offset);
            List<List<String>> rows = columns.isEmpty() ? List.of() : jdbc.query(
                    select + from + " order by " + String.join(", ", order) + " limit ? offset ?",
                    (row, i) -> {
                        List<String> line = new ArrayList<>(columns.size());
                        for (int column = 1; column <= columns.size(); column++) {
                            line.add(row.getString(column));
                        }
                        return line;
                    }, values.toArray());
            return new Page(columns, rows, total, offset, PAGE);
        });
    }

    private static String quote(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }
}
