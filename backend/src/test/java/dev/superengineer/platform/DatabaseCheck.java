package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the database logins and migrations in the real application with a real, empty PostgreSQL.
 * Run twice, with {@code first} and then {@code restarted} against the same database: see box/check.sh.
 */
final class DatabaseCheck {

    private static final HttpClient http = HttpClient.newHttpClient();
    private static final ObjectMapper json = new ObjectMapper();

    private static int checked;
    private static int failed;
    private static ConfigurableApplicationContext app;
    private static JdbcTemplate jdbc;
    private static String base;

    public static void main(String[] args) throws Exception {
        app = new SpringApplication(PlatformApplication.class)
                .run("--server.port=0", "--spring.datasource.url=" + args[1]);
        jdbc = app.getBean(JdbcTemplate.class);
        TestRequirement.create(app);
        base = "http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + "/api/db";
        if (args[0].equals("first")) {
            first();
        } else {
            restarted();
        }
        app.close();
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void first() throws Exception {
        check(one("select current_user").equals("app_runtime"), "the application is app_runtime");
        check(one("select rolsuper::text from pg_roles where rolname = current_user").equals("false"),
                "which is not a superuser");
        check(refused("alter table adm_definition disable trigger all"), "it cannot switch protections off");
        check(refused("truncate req_item cascade"), "it cannot truncate");
        check(refused("delete from adm_migration"), "it cannot delete the migration record");
        check(refused("insert into adm_migration values (99, 'x', 'x', 'x', 'x', 1)"), "or add to it");
        check(refused("set role platform"), "it cannot become the superuser");
        check(refused("copy (select 1) to program 'true'"), "it cannot run commands");
        JsonNode empty = json.readTree(get("/schema").body());
        check(empty.path("tables").isEmpty() && empty.path("relations").isEmpty() && empty.path("others").isEmpty(),
                "an empty application: " + empty);
        check(get("/migrations").body().equals("[]"), "no migrations");

        String tables = """
                create table account (id bigint generated always as identity primary key, code text not null unique);
                create table journal (id bigint generated always as identity primary key,
                    account_id bigint references account, amount numeric(20,2) not null default 0 check (amount >= 0),
                    status text not null default 'draft');
                create index journal_status on journal (status);
                create function keep_posted() returns trigger language plpgsql as $$
                begin
                    if old.status = 'posted' then raise exception 'posted by % is final', current_user; end if;
                    return new;
                end $$;
                create trigger keep before update on journal for each row execute function keep_posted();
                create view posted as select * from journal where status = 'posted';
                insert into account (code) values ('1000'), ('2000');
                """;
        JsonNode checkAnswer = checkSql(tables);
        check(checkAnswer.path("ok").asBoolean(), "good SQL passes: " + checkAnswer);
        for (String expected : List.of("table|account", "column|journal.amount", "index|journal.journal_status",
                "trigger|journal.keep", "function|keep_posted()", "view|posted")) {
            String[] part = expected.split("\\|");
            check(has(checkAnswer, "added", part[0], part[1]), "the check reports " + expected);
        }
        check(checkAnswer.path("dataLoss").isEmpty(), "nothing is lost");
        check(one("select count(*)::text from pg_tables where schemaname = 'app'").equals("0"), "a check leaves nothing");

        check(post("/migrations", Map.of("name", "first_tables", "sql", tables)).statusCode() == 400,
                "a note is required");
        // The data model document is gone: what is left in the table is not served.
        jdbc.update("insert into adm_definition (type, name, version, content, note) "
                + "values ('data_model', 'main', 1, 'text', 'n') on conflict do nothing");
        String definitions = base.replace("/db", "/definitions");
        check(read(definitions).equals("[]") && status(definitions + "/data_model/main") == 404,
                "old data model documents are not served");
        HttpResponse<String> applied = apply("first_tables", tables);
        check(applied.statusCode() == 201 && json.readTree(applied.body()).path("number").asInt() == 1,
                "applied as number 1: " + applied.body());
        check(apply("first_tables", "select 1").body().contains("already applied"), "a name is used once");
        check(refused("update adm_migration set note = 'x'"), "the record cannot be changed");
        check(json.readTree(get("/migrations/1").body()).path("sql").asText().equals(tables), "the SQL is kept");

        JsonNode schema = json.readTree(get("/schema").body());
        check(schema.path("tables").size() == 2 && schema.path("tables").get(0).path("rows").asInt() == 2,
                "the schema shows two tables and their rows: " + schema);

        check(schema.path("tables").get(1).path("columns").findValuesAsText("name")
                .equals(List.of("id", "account_id", "amount", "status")), "columns in the table's order: " + schema);
        check(schema.path("tables").get(0).path("primaryKey").toString().equals("[\"id\"]"), "primary key: " + schema);
        JsonNode relation = schema.path("relations").get(0);
        check(schema.path("relations").size() == 1 && relation.path("from").asText().equals("journal")
                && relation.path("to").asText().equals("account")
                && relation.path("fromColumns").toString().equals("[\"account_id\"]")
                && relation.path("toColumns").toString().equals("[\"id\"]")
                && relation.path("optional").asBoolean() && !relation.path("single").asBoolean(),
                "the foreign key: " + relation);

        // The running application can use the tables but not change them; triggers run with its rights only.
        jdbc.update("insert into app.journal (account_id, amount, status) values (1, 10.05, 'posted')");
        try {
            jdbc.update("update app.journal set amount = 1");
            check(false, "the trigger stops the update");
        } catch (RuntimeException e) {
            check(e.getMessage().contains("posted by app_runtime is final"), "the trigger runs as app_runtime: " + e);
        }
        check(refused("drop table app.journal"), "the application cannot drop its tables");
        check(refused("alter table app.journal disable trigger keep"), "or disable their triggers");

        // What a migration must not be able to do.
        for (String forbidden : List.of(
                "select * from public.req_item",
                "select * from public.adm_definition",
                "delete from public.process_instances",
                "update public.adm_migration set note = 'x'",
                "delete from public.adm_migration",
                "create table public.mine (x int)",
                "create table mine (x bigint references public.req_item)",
                "drop table public.req_item cascade",
                "set role platform; create table mine (x int)",
                "reset role; select * from public.req_item",
                "set session authorization platform",
                "alter role app_builder superuser",
                "create role other superuser",
                "create extension dblink",
                "copy (select 1) to program 'true'",
                "select pg_read_file('/etc/passwd')",
                "create function f() returns int language c as 'x'",
                "create table mine (x int); commit",
                "create table mine (x int); commit; select 1/0",
                "create table mine (x int); end",
                "create table mine (x int); rollback",
                "create table mine (x int); abort",
                "create table mine (x int); begin",
                "create table mine (x int); savepoint s",
                "create table mine (x int); prepare transaction 'p'",
                "create table mine (x int); do $$ begin commit; end $$",
                "create table mine (x int); create procedure p() language plpgsql as 'begin commit; end'; call p()",
                "create index concurrently on journal (amount)",
                "create table mine (x int); select 1/0",
                "create table mine (x int, y int references account deferrable initially deferred); "
                        + "insert into mine values (1, 999)",
                "create temp table pg_class (x int); create table mine (x int); select 1/0",
                "select pg_sleep(60)")) {
            JsonNode answer = checkSql(forbidden);
            check(!answer.path("ok").asBoolean() && !answer.path("error").asText().isEmpty(),
                    "refused by check: " + forbidden + " -> " + answer);
            HttpResponse<String> attempt = apply("attempt", forbidden);
            check(attempt.statusCode() == 400, "refused by apply: " + forbidden + " -> " + attempt.body());
        }
        check(one("select count(*)::text from pg_tables where tablename = 'mine'").equals("0"), "nothing of them stayed");
        check(one("select count(*)::text from adm_migration").equals("1"), "and none is recorded");

        // A temporary table cannot hide the catalog from the report.
        JsonNode hidden = checkSql("create temp table pg_class (relname text); create table mine (x int)");
        check(has(hidden, "added", "table", "mine"), "the report cannot be fooled: " + hidden);
        JsonNode path = checkSql("set search_path = pg_catalog; create table app.mine (x int)");
        check(has(path, "added", "table", "mine") && path.path("changes").size() == 2, "nor by search_path: " + path);

        JsonNode loss = checkSql("delete from account where code = '2000'; alter table journal drop column status cascade");
        check(loss.path("ok").asBoolean() && loss.path("dataLoss").toString().contains("journal.status")
                && loss.path("dataLoss").toString().contains("account goes from 2 to 1"), "data loss is listed: " + loss);
        JsonNode dropped = checkSql("drop table journal cascade");
        check(dropped.path("dataLoss").toString().contains("table journal is removed"), "a dropped table: " + dropped);
        check(one("select count(*)::text from app.journal").equals("1"), "and it is still there");

        check(apply("more", "alter table account add column name text").statusCode() == 201, "a second one applies");
    }

    private static void restarted() throws Exception {
        check(json.readTree(get("/migrations").body()).size() == 2, "both migrations are remembered");
        check(one("select count(*)::text from app.journal").equals("1"), "the data is kept");
        check(apply("third", "create table cost_centre (code text primary key)").statusCode() == 201, "number 3 applies");
        // One to one, two columns together, and a table that points at itself.
        check(apply("keys", """
                create table period (year int, month int, primary key (year, month));
                create table close (year int not null, month int not null, parent bigint, id bigint primary key,
                    unique (year, month), foreign key (year, month) references period,
                    foreign key (parent) references close)""").statusCode() == 201, "number 4 applies");
        Map<String, JsonNode> relations = new java.util.HashMap<>();
        json.readTree(get("/schema").body()).path("relations")
                .forEach(r -> relations.put(r.path("from").asText() + ">" + r.path("to").asText(), r));
        JsonNode pair = relations.get("close>period");
        check(pair != null && pair.path("fromColumns").toString().equals("[\"year\",\"month\"]")
                && pair.path("single").asBoolean() && !pair.path("optional").asBoolean(), "two columns: " + pair);
        JsonNode self = relations.get("close>close");
        check(self != null && self.path("optional").asBoolean() && !self.path("single").asBoolean(), "itself: " + self);
        jdbc.update("insert into app.cost_centre values ('a')");
        check(one("select count(*)::text from app.cost_centre").equals("1"), "a new table is usable at once");
        check(refused("delete from adm_migration"), "the restart did not widen the rights");
        check(refused("update platform_schema_history set success = false"), "on either record");
        rows();
    }

    private static void rows() throws Exception {
        check(apply("viewer", """
                create table viewer (id int primary key, "Odd ""name" text, amount numeric(20,2));
                insert into viewer select i, case when i = 3 then '50%' when i = 4 then null else 'row ' || i end,
                    12345678901234567.25 from generate_series(1, 130) i""").statusCode() == 201, "a table to view");
        JsonNode first = json.readTree(get("/tables/viewer/rows").body());
        check(first.path("total").asLong() == 130 && first.path("rows").size() == 100, "a page of 100");
        check(first.path("columns").toString().equals("[\"id\",\"Odd \\\"name\",\"amount\"]"),
                "columns: " + first.path("columns"));
        check(first.path("rows").get(0).get(2).asText().equals("12345678901234567.25"), "money stays exact");
        check(first.path("rows").get(3).get(1).isNull(), "null stays null");
        JsonNode next = json.readTree(get("/tables/viewer/rows?offset=100").body());
        check(next.path("rows").size() == 30 && next.path("rows").get(0).get(0).asText().equals("101"), "the rest");
        JsonNode sorted = json.readTree(get("/tables/viewer/rows?sort=id&desc=true").body());
        check(sorted.path("rows").get(0).get(0).asText().equals("130"), "sorted");
        JsonNode found = json.readTree(get("/tables/viewer/rows?search=%25").body());
        check(found.path("total").asLong() == 1, "% is searched for as itself: " + found.path("total"));
        check(get("/tables/viewer/rows?sort=nothing").statusCode() == 400, "an unknown column");
        for (String name : List.of("sec_user", "public.sec_user", "pg_authid", "nothing", "viewer%22%20--")) {
            check(get("/tables/" + name + "/rows").statusCode() == 404, "only the application's tables: " + name);
        }
    }

    private static String one(String sql) {
        return jdbc.queryForObject(sql, String.class);
    }

    private static boolean refused(String sql) {
        try {
            jdbc.execute(sql);
            return false;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private static boolean has(JsonNode answer, String change, String kind, String name) {
        for (JsonNode node : answer.path("changes")) {
            if (node.path("change").asText().equals(change) && node.path("kind").asText().equals(kind)
                    && node.path("name").asText().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String read(String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private static int status(String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, Map<String, ?> body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode checkSql(String sql) throws Exception {
        return json.readTree(post("/check", Map.of("sql", sql)).body());
    }

    private static HttpResponse<String> apply(String name, String sql) throws Exception {
        return post("/migrations", Map.of("name", name, "sql", sql, "note", "test", "requirements", List.of("FR-01")));
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
