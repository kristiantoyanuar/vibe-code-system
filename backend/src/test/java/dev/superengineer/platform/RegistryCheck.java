package dev.superengineer.platform;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.kie.kogito.internal.process.workitem.KogitoWorkItem;
import org.kie.kogito.process.ProcessInstance;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.kie.kogito.process.bpmn2.BpmnVariables;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Self-checking test of ProcessRegistry in the real application with a real, empty PostgreSQL. Run twice in two
 * Java processes, with {@code first} and then {@code restarted} against the same database: see box/check.sh.
 * The only stand-in is the PostJournal action. ReturnToDraft is left without code on purpose.
 */
final class RegistryCheck {

    private static final String NAME = "journal-approval";
    private static final BigDecimal AMOUNT = new BigDecimal("800000000.05");
    private static final List<String> posted = new ArrayList<>();
    private static final HttpClient http = HttpClient.newHttpClient();

    private static int checked;
    private static int failed;
    private static ConfigurableApplicationContext app;
    private static ProcessRegistry registry;
    private static JdbcTemplate jdbc;
    private static TransactionTemplate transaction;
    private static String good;

    public static void main(String[] args) throws Exception {
        try (var in = RegistryCheck.class.getResourceAsStream("/journal-approval.bpmn")) {
            good = new String(in.readAllBytes());
        }
        start(args[1]);
        TestRequirement.create(app);
        if (args[0].equals("first")) {
            first();
        } else {
            restarted();
        }
        app.close();
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void start(String databaseUrl) {
        SpringApplication application = new SpringApplication(PlatformApplication.class);
        application.addInitializers(context -> ((GenericApplicationContext) context).registerBean(ProcessAction.class,
                () -> new ProcessAction() {
                    @Override
                    public String name() {
                        return "PostJournal";
                    }

                    @Override
                    public void run(KogitoWorkItem item) {
                        posted.add(item.getProcessInstanceStringId());
                    }
                }));
        app = application.run("--server.port=0", "--spring.datasource.url=" + databaseUrl);
        registry = app.getBean(ProcessRegistry.class);
        jdbc = app.getBean(JdbcTemplate.class);
        transaction = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
    }

    private static void first() throws Exception {
        check(registry.status().loaded().isEmpty(), "an empty database has no processes");
        unusable(() -> registry.newest(NAME), "has been saved");

        check(save(good).statusCode() == 201, "version 1 is saved");
        check(versions().equals("[1]"), "version 1 is loaded at once: " + versions());
        run("a", registry.newest(NAME));

        // Version 2 will have no runs; version 3 decides on the amount. Neither needs a restart.
        check(save(good).statusCode() == 201, "version 2 is saved");
        check(save(good.replace("secondNeeded = true", "amount > 900000000")).statusCode() == 201, "version 3 is saved");
        check(versions().equals("[1, 2, 3]"), "all three are loaded: " + versions());
        check(registry.newest(NAME).version().equals("3"), "new runs use version 3");
        run("b", registry.newest(NAME));
        check(registry.get(NAME, 3).instances().findById(id("a")).isEmpty(), "version 3 does not see version 1 runs");

        // A refused text is not stored or loaded.
        HttpResponse<String> refused = save(good.replace("secondNeeded = true", "foreign = true"));
        check(refused.statusCode() == 400 && refused.body().contains("unknown value 'foreign'"),
                "refused with the reason: " + refused.statusCode() + " " + refused.body());

        // A save that rolls back is never loaded.
        DefinitionController definitions = app.getBean(DefinitionController.class);
        transaction.executeWithoutResult(status -> {
            definitions.save("bpmn", NAME, new DefinitionController.NewDefinition(good, "rolled back", List.of("FR-01")));
            check(versions().equals("[1, 2, 3]"), "not loaded before the commit: " + versions());
            status.setRollbackOnly();
        });
        check(versions().equals("[1, 2, 3]") && rows("adm_definition") == 3, "not loaded after a rollback: " + versions());

        // The run is written in the caller's transaction.
        int before = rows("process_instances");
        transaction.executeWithoutResult(status -> {
            start(registry.newest(NAME));
            status.setRollbackOnly();
        });
        check(before == 2 && rows("process_instances") == 2, "a rolled back run is not stored: " + before);

        // Saved versions are kept as they are.
        kept("update adm_definition set content = 'x' where type = 'bpmn' and version = 1");
        kept("update adm_definition set type = 'data_model' where type = 'bpmn' and version = 1");
        kept("delete from adm_definition where type = 'bpmn'");
        // The application may not truncate at all; the trigger still stops the superuser.
        try {
            jdbc.execute("truncate adm_definition");
            check(false, "the application truncated adm_definition");
        } catch (RuntimeException e) {
            check(String.valueOf(e.getCause()).contains("permission denied"), "truncate: " + e.getCause());
        }
        try (var admin = java.sql.DriverManager.getConnection(
                app.getEnvironment().getProperty("spring.datasource.url"), "platform", "");
                var statement = admin.createStatement()) {
            statement.execute("truncate adm_definition");
            check(false, "the superuser truncated adm_definition");
        } catch (java.sql.SQLException e) {
            check(e.getMessage().contains("cannot be edited or deleted"), "truncate as superuser: " + e.getMessage());
        }
        jdbc.update("insert into adm_definition (type, name, version, content, note) values ('data_model', 'm', 1, 'a', '')");
        check(jdbc.update("update adm_definition set content = 'b' where type = 'data_model'") == 1
                && jdbc.update("delete from adm_definition where type = 'data_model'") == 1, "data models are not affected");

        // A version that cannot be loaded, as if written by an older application.
        jdbc.update("insert into adm_definition (type, name, version, content, note) values ('bpmn', ?, 4, '<nonsense/>', 'x')",
                NAME);
        String health = get("/api/health");
        check(health.contains("\"engine\":\"UP\"") && health.contains("\"journal-approval\":[1,2,3]"), health);
    }

    private static void restarted() throws Exception {
        check(versions().equals("[1, 3]"), "versions with runs are loaded, the unused one is not: " + versions());
        String health = get("/api/health");
        check(health.contains("\"engine\":\"UP\"") && health.contains("\"version\":4")
                && health.contains("\"processDefinitions\":1"), "the broken version is reported: " + health);
        unusable(() -> registry.newest(NAME), "version 4 cannot be used");
        unusable(() -> registry.get(NAME, 4), "must be BPMN 2.0 definitions");

        // Run a, on version 1, waits for the first approval, then the second, then posts.
        BpmnProcess one = registry.get(NAME, 1);
        transaction.executeWithoutResult(status -> {
            Object amount = one.instances().findById(id("a")).orElseThrow().variables().toMap().get("amount");
            check(amount instanceof BigDecimal stored && stored.equals(AMOUNT),
                    "the amount comes back exactly: " + (amount == null ? null : amount.getClass().getName() + " " + amount));
        });
        complete(one, "a", Map.of("decision", "approved", "secondNeeded", true), "second-approval");
        complete(one, "a", Map.of("decision", "approved"), null);
        check(posted.equals(List.of(id("a"))), "run a was posted once: " + posted);

        // Run b, on version 3, compares the stored amount: 800000000.05 is not above 900000000.
        complete(registry.get(NAME, 3), "b", Map.of("decision", "approved"), null);
        check(posted.equals(List.of(id("a"), id("b"))), "run b was posted without a second approval: " + posted);
        check(rows("process_instances") == 0, "finished runs are removed");

        // A new save replaces the broken newest version.
        check(save(good).statusCode() == 201, "version 5 is saved");
        check(registry.newest(NAME).version().equals("5"), "new runs use version 5");

        // An action without code is an error the caller can see, and the transaction can undo it.
        run("c", registry.newest(NAME));
        transaction.executeWithoutResult(status -> {
            var instance = registry.newest(NAME).instances().findById(id("c")).orElseThrow();
            instance.completeWorkItem(instance.workItems().getFirst().getId(), new HashMap<>(Map.of("decision", "rejected")));
            check(instance.error().map(e -> e.errorMessage().contains("no code yet for the action ReturnToDraft")).orElse(false),
                    "the missing action is reported");
            status.setRollbackOnly();
        });
        complete(registry.newest(NAME), "c", Map.of("decision", "approved", "secondNeeded", false), null);
        check(posted.size() == 3, "after the rollback the step still waits and can be approved");
    }

    // Runs. Their ids are kept in a table of the test's own, to be found again after the restart.

    private static void run(String key, BpmnProcess process) {
        transaction.executeWithoutResult(status -> {
            String id = start(process);
            jdbc.execute("create table if not exists check_run (key text primary key, id text not null)");
            jdbc.update("insert into check_run values (?, ?)", key, id);
        });
    }

    private static String start(BpmnProcess process) {
        var instance = process.createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount", AMOUNT))));
        instance.start();
        check(instance.error().isEmpty() && instance.status() == ProcessInstance.STATE_ACTIVE, "the run starts");
        return instance.id();
    }

    private static String id(String key) {
        return jdbc.queryForObject("select id from check_run where key = ?", String.class, key);
    }

    /** One person's action in its own transaction. Then the run waits at the named step, or has ended. */
    private static void complete(BpmnProcess process, String key, Map<String, Object> answer, String thenWaits) {
        transaction.executeWithoutResult(status -> {
            var instance = process.instances().findById(id(key)).orElseThrow();
            instance.completeWorkItem(instance.workItems().getFirst().getId(), new HashMap<>(answer));
            check(instance.error().isEmpty(), key + ": " + instance.error().map(e -> e.errorMessage()).orElse(""));
        });
        transaction.executeWithoutResult(status -> {
            String waits = process.instances().findById(id(key))
                    .map(i -> (String) i.workItems().getFirst().getParameters().get("TaskName")).orElse(null);
            check(java.util.Objects.equals(waits, thenWaits), key + " waits at " + waits + ", expected " + thenWaits);
        });
    }

    // The application

    private static HttpResponse<String> save(String bpmn) throws IOException, InterruptedException {
        String escaped = bpmn.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        return http.send(HttpRequest.newBuilder(uri("/api/definitions/bpmn/" + NAME))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"content\":\"" + escaped + "\",\"note\":\"check\",\"requirements\":[\"FR-01\"]}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String get(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }

    private static URI uri(String path) {
        return URI.create("http://127.0.0.1:" + app.getEnvironment().getProperty("local.server.port") + path);
    }

    private static String versions() {
        return String.valueOf(registry.status().loaded().getOrDefault(NAME, new java.util.TreeSet<>()));
    }

    private static int rows(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    // Checks

    private static void kept(String sql) {
        try {
            jdbc.execute(sql);
            check(false, "should be refused: " + sql);
        } catch (RuntimeException e) {
            check(e.getMessage().contains("cannot be edited or deleted"), sql + ": " + e.getMessage());
        }
    }

    private static void unusable(Runnable use, String because) {
        try {
            use.run();
            check(false, "should not be usable: " + because);
        } catch (RuntimeException e) {
            check(e.getMessage().contains(because), e.getMessage());
        }
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
