package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.conflict;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Suites of test cases, and runs of a suite, a requirement or a release (docs/quality-management-plan.md, section 2).
 * A run fixes its list of cases and the deployed versions when it is asked for, runs one at a time in the background,
 * and runs those stored versions whatever the drafts hold by then.
 */
@Component
class TestSuites implements SmartInitializingSingleton {

    /** One case in a manifest, or why it cannot be run (problem). */
    record Item(long caseId, Integer revision, String subjectKind, String subject, String kind, String name,
            Integer version, String problem) {}

    private static final Logger LOG = LoggerFactory.getLogger(TestSuites.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TestCatalog catalog;
    private final ServiceTester services;
    private final ScreenTester screens;
    private final ScreenController screenPages;
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutorService queue = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "test-runs");
        thread.setDaemon(true);
        return thread;
    });

    TestSuites(JdbcTemplate jdbc, PlatformTransactionManager transactions, TestCatalog catalog, ServiceTester services,
            ScreenTester screens, ScreenController screenPages) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.catalog = catalog;
        this.services = services;
        this.screens = screens;
        this.screenPages = screenPages;
    }

    /** What was waiting or running when the application stopped is not finished: it can be run again. */
    @Override
    public void afterSingletonsInstantiated() {
        jdbc.update("update adm_test_batch set state = 'interrupted', finished_at = now() "
                + "where state in ('queued', 'running')");
    }

    // ---- suites

    List<Map<String, Object>> suites(boolean archived) {
        return jdbc.queryForList("""
                select s.id, s.name, s.purpose, cardinality(s.cases) as cases, s.draft_revision as "draftRevision",
                       s.archived_at::text as "archivedAt", s.archive_reason as "archiveReason",
                       (select max(revision) from adm_test_suite_revision r where r.suite_id = s.id) as revision
                from adm_test_suite s where s.archived_at is null or ? order by s.name""", archived);
    }

    /** The draft's cases and every published revision. */
    Map<String, Object> suite(long id) {
        Map<String, Object> answer = new LinkedHashMap<>(jdbc.queryForList("""
                        select id, name, purpose, to_jsonb(cases)::text as cases, draft_revision as "draftRevision",
                               archived_at::text as "archivedAt", archive_reason as "archiveReason"
                        from adm_test_suite where id = ?""", id)
                .stream().findFirst().orElseThrow(() -> notFound("no test suite " + id)));
        List<?> ids = (List<?>) read((String) answer.get("cases"));
        answer.put("cases", ids.stream().map(each -> describe(((Number) each).longValue(), null)).toList());
        List<Map<String, Object>> revisions = jdbc.queryForList("""
                select revision, name, purpose, cases::text as cases, created_at::text as created_at
                from adm_test_suite_revision where suite_id = ? order by revision desc""", id);
        for (Map<String, Object> revision : revisions) {
            revision.put("cases", pins((String) revision.get("cases")).stream()
                    .map(pin -> describe(pin.get("caseId").longValue(), pin.get("revision").intValue())).toList());
        }
        answer.put("revisions", revisions);
        return answer;
    }

    private Map<String, Object> describe(long caseId, Integer revision) {
        Map<String, Object> row = new LinkedHashMap<>(jdbc.queryForList("""
                        select c.subject_kind, c.subject, c.kind, v.name, v.revision
                        from adm_test_case c join adm_test_case_revision v on v.case_id = c.id
                        where c.id = ? and (?::int is null or v.revision = ?::int) order by v.revision desc limit 1""",
                        caseId, revision, revision)
                .stream().findFirst().orElseThrow(() -> bad("no test case " + caseId)));
        row.put("caseId", caseId);
        return row;
    }

    /**
     * Creates a suite (no id) or changes its draft. expectedRevision is the draft revision that was read, so that two
     * editors cannot overwrite each other. With archive true and a reason the suite is archived.
     */
    Map<String, Object> save(Long id, String name, String purpose, List<Long> cases, Integer expectedRevision,
            boolean archive, String reason) {
        catalog.sync();
        if (cases != null) {
            if (cases.size() > 500 || new LinkedHashSet<>(cases).size() != cases.size()) {
                throw bad("cases is a list of up to 500 different case ids");
            }
            cases.forEach(each -> describe(each, null));
        }
        if (name != null && (name.isBlank() || name.length() > 100)) {
            throw bad("name is 1 to 100 characters");
        }
        String list = cases == null ? null : "{" + String.join(",", cases.stream().map(String::valueOf).toList()) + "}";
        try {
            if (id == null) {
                if (name == null || purpose == null || purpose.isBlank()) {
                    throw bad("a new suite needs a name and a purpose");
                }
                long created = jdbc.queryForObject("""
                        insert into adm_test_suite (name, purpose, cases)
                        values (?, ?, coalesce(?::bigint[], '{}')) returning id""", Long.class, name.strip(),
                        purpose.strip(), list);
                return Map.of("id", created, "draftRevision", 1, "change", "created");
            }
            if (expectedRevision == null) {
                throw bad("expectedRevision is required: the draftRevision that test_suite_get gave");
            }
            if (archive && (reason == null || reason.isBlank())) {
                throw bad("archiving needs a reason");
            }
            int changed = jdbc.update("""
                    update adm_test_suite set name = coalesce(?, name), purpose = coalesce(?, purpose),
                           cases = coalesce(?::bigint[], cases), draft_revision = draft_revision + 1,
                           archived_at = case when ? then now() end, archive_reason = case when ? then ? end
                    where id = ? and draft_revision = ?""", name == null ? null : name.strip(),
                    purpose == null || purpose.isBlank() ? null : purpose.strip(), list, archive, archive, reason, id,
                    expectedRevision);
            if (changed == 0) {
                suite(id);
                throw conflict("the suite has changed since it was read: read it again");
            }
            return Map.of("id", id, "draftRevision", expectedRevision + 1, "change", archive ? "archived" : "saved");
        } catch (DuplicateKeyException e) {
            throw conflict("there is already a suite called '" + name + "'");
        }
    }

    /**
     * Publishes the draft as the next revision, pinning each case's latest revision. With fromRevision, publishes an
     * earlier revision's pinned cases again instead.
     */
    Map<String, Object> publish(long id, Integer expectedRevision, Integer fromRevision) {
        catalog.sync();
        return transaction.execute(status -> {
            Map<String, Object> suite = jdbc.queryForList("""
                            select name, purpose, to_jsonb(cases)::text as cases, draft_revision, archived_at
                            from adm_test_suite where id = ? for update""", id)
                    .stream().findFirst().orElseThrow(() -> notFound("no test suite " + id));
            if (suite.get("archived_at") != null) {
                throw conflict("the suite is archived");
            }
            if (expectedRevision == null || expectedRevision != (int) suite.get("draft_revision")) {
                throw conflict("expectedRevision must be the suite's draftRevision, " + suite.get("draft_revision"));
            }
            String pinned;
            if (fromRevision == null) {
                List<Map<String, Object>> pins = new ArrayList<>();
                for (Object each : (List<?>) read((String) suite.get("cases"))) {
                    long caseId = ((Number) each).longValue();
                    pins.add(Map.of("caseId", caseId, "revision", describe(caseId, null).get("revision")));
                }
                if (pins.isEmpty()) {
                    throw bad("a suite with no cases cannot be published");
                }
                pinned = write(pins);
            } else {
                pinned = jdbc.queryForList("select cases::text from adm_test_suite_revision "
                                + "where suite_id = ? and revision = ?", String.class, id, fromRevision)
                        .stream().findFirst().orElseThrow(() -> notFound("no revision " + fromRevision));
            }
            int next = jdbc.queryForObject("select coalesce(max(revision), 0) + 1 from adm_test_suite_revision "
                    + "where suite_id = ?", Integer.class, id);
            jdbc.update("insert into adm_test_suite_revision (suite_id, revision, name, purpose, cases) "
                    + "values (?, ?, ?, ?, ?::jsonb)", id, next, suite.get("name"), suite.get("purpose"), pinned);
            return Map.of("id", id, "revision", next);
        });
    }

    // ---- runs

    /** Asks for a run and answers at once with its number. The same requestKey gives the same run. */
    Map<String, Object> start(Long suite, Integer revision, String code, String release, Long retryOf,
            String requestKey, String startedBy, List<String> scope) {
        if ((suite == null ? 0 : 1) + (code == null ? 0 : 1) + (release == null ? 0 : 1) + (retryOf == null ? 0 : 1) != 1) {
            throw bad("give one of suite, code, release or retryOf");
        }
        String key = requestKey == null || requestKey.isBlank() ? null : requestKey;
        if (key != null) {
            var earlier = jdbc.queryForList("select id from adm_test_batch where request_key = ?", Long.class, key);
            if (!earlier.isEmpty()) {
                return Map.of("runId", earlier.get(0), "repeated", true);
            }
        }
        List<Map<String, Object>> cases = catalog.cases();
        String kind;
        String target;
        Integer pinnedRevision = null;
        List<Item> manifest = new ArrayList<>();
        List<String> uncovered = new ArrayList<>();
        if (retryOf != null) {
            Map<String, Object> old = jdbc.queryForList("""
                            select target_kind, target, suite_revision, manifest::text as manifest,
                                   uncovered::text as uncovered, state from adm_test_batch where id = ?""", retryOf)
                    .stream().findFirst().orElseThrow(() -> notFound("no such suite, requirement or release run"));
            if (!List.of("done", "interrupted").contains(old.get("state"))) {
                throw conflict("that run has not finished");
            }
            kind = (String) old.get("target_kind");
            target = (String) old.get("target");
            pinnedRevision = (Integer) old.get("suite_revision");
            manifest.addAll(manifest((String) old.get("manifest")));
            ((List<?>) read((String) old.get("uncovered"))).forEach(each -> uncovered.add((String) each));
        } else if (suite != null) {
            kind = "suite";
            Map<String, Object> published = jdbc.queryForList("""
                            select name, revision, cases::text as cases from adm_test_suite_revision
                            where suite_id = ? and (?::int is null or revision = ?::int)
                            order by revision desc limit 1""", suite, revision, revision)
                    .stream().findFirst()
                    .orElseThrow(() -> notFound("no published revision of suite " + suite + ": publish it first"));
            target = (String) published.get("name");
            pinnedRevision = (Integer) published.get("revision");
            for (Map<String, Number> pin : pins((String) published.get("cases"))) {
                long caseId = pin.get("caseId").longValue();
                int wanted = pin.get("revision").intValue();
                Map<String, Object> current = cases.stream()
                        .filter(c -> ((Number) c.get("id")).longValue() == caseId).findFirst().orElse(null);
                Map<String, Object> pinned = describe(caseId, wanted);
                String problem = current == null ? "the case is no longer in what runs"
                        : (int) current.get("revision") != wanted
                                ? "what runs holds revision " + current.get("revision") + " of this case, the suite "
                                        + "pins revision " + wanted + ": publish the suite again"
                                : null;
                manifest.add(new Item(caseId, wanted, (String) pinned.get("subject_kind"),
                        (String) pinned.get("subject"), (String) pinned.get("kind"), (String) pinned.get("name"),
                        current == null ? null : (Integer) current.get("live_version"), problem));
            }
        } else {
            kind = code != null ? "requirement" : "release";
            target = code != null ? code : release;
            Set<String> wanted = new LinkedHashSet<>(scope);
            Set<Object> named = new LinkedHashSet<>();
            for (Map<String, Object> c : cases) {
                List<?> proves = (List<?>) c.get("proves");
                if (proves.stream().anyMatch(wanted::contains)) {
                    named.addAll(proves);
                    manifest.add(new Item(((Number) c.get("id")).longValue(), (Integer) c.get("revision"),
                            (String) c.get("subject_kind"), (String) c.get("subject"), (String) c.get("kind"),
                            (String) c.get("name"), (Integer) c.get("live_version"), null));
                }
            }
            wanted.stream().filter(w -> w.startsWith("AC") && !named.contains(w)).forEach(uncovered::add);
        }
        Long id;
        try {
            id = jdbc.queryForObject("""
                    insert into adm_test_batch (request_key, target_kind, target, suite_revision, manifest, uncovered,
                                                started_by, retry_of)
                    values (?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?) returning id""", Long.class, key, kind, target,
                    pinnedRevision, write(manifest), write(uncovered), startedBy, retryOf);
        } catch (DuplicateKeyException e) {
            return Map.of("runId", jdbc.queryForObject("select id from adm_test_batch where request_key = ?",
                    Long.class, key), "repeated", true);
        }
        long batch = id;
        queue.execute(() -> execute(batch, manifest, startedBy));
        return Map.of("runId", batch, "state", "queued", "cases", manifest.size(), "uncovered", uncovered);
    }

    private void execute(long batch, List<Item> manifest, String startedBy) {
        List<String> problems = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        try {
            jdbc.update("update adm_test_batch set state = 'running' where id = ? and state = 'queued'", batch);
            Map<String, List<Item>> subjects = new LinkedHashMap<>();
            for (Item item : manifest) {
                if (item.problem() != null) {
                    problems.add(item.subject() + " " + item.name() + ": " + item.problem());
                    failed++;
                } else {
                    subjects.computeIfAbsent(item.subjectKind() + ":" + item.subject() + ":" + item.version(),
                            k -> new ArrayList<>()).add(item);
                }
            }
            for (List<Item> items : subjects.values()) {
                Item first = items.get(0);
                Map<String, String> outcomes = new LinkedHashMap<>();
                try {
                    Map<String, Object> run = first.subjectKind().equals("service") ? runService(items, startedBy)
                            : runScreen(items, startedBy);
                    if (run.get("runId") instanceof Number runId) {
                        jdbc.update("insert into adm_test_batch_run (batch_id, run_id, on_live) values (?, ?, ?)", batch,
                                runId.longValue(), first.version().equals(liveVersion(first)));
                        jdbc.query("select name, kind, outcome from adm_test_result where run_id = ?", row -> {
                            outcomes.put(row.getString("kind") + ":" + row.getString("name"), row.getString("outcome"));
                        }, runId.longValue());
                    } else {
                        problems.add(first.subject() + ": " + (run.get("errors") != null ? run.get("errors")
                                : run.get("problems") != null ? run.get("problems") : run.get("note")));
                    }
                } catch (RuntimeException e) {
                    problems.add(first.subject() + ": " + e.getMessage());
                }
                for (Item item : items) {
                    String outcome = outcomes.get(item.kind() + ":" + item.name());
                    if ("passed".equals(outcome)) {
                        passed++;
                    } else if (outcome == null || outcome.equals("skipped")) {
                        skipped++;
                    } else {
                        failed++;
                    }
                }
            }
        } catch (RuntimeException e) {
            LOG.error("Test run {} stopped", batch, e);
            problems.add("the run stopped: " + e.getMessage());
        }
        // A run in which nothing ran has proved nothing.
        String outcome = passed > 0 && failed == 0 && skipped == 0 && problems.isEmpty() ? "passed" : "failed";
        jdbc.update("""
                update adm_test_batch set state = 'done', outcome = ?, passed = ?, failed = ?, skipped = ?,
                       problems = ?::jsonb, finished_at = now() where id = ?""",
                outcome, passed, failed, skipped, write(problems), batch);
    }

    private Integer liveVersion(Item item) {
        String table = item.subjectKind().equals("screen") ? "adm_screen" : "adm_service";
        return jdbc.queryForList("select live_version from " + table + " where name = ?", Integer.class, item.subject())
                .stream().findFirst().orElse(null);
    }

    private Map<String, Object> runService(List<Item> items, String startedBy) {
        Item first = items.get(0);
        String files = jdbc.queryForObject("select files::text from adm_service_version where service = ? and version = ?",
                String.class, first.subject(), first.version());
        Set<String> exact = new LinkedHashSet<>();
        items.forEach(item -> exact.add(item.kind() + ":" + item.name()));
        return services.runExact(first.subject(), ServiceHost.files(files), exact, startedBy);
    }

    private Map<String, Object> runScreen(List<Item> items, String startedBy) {
        Item first = items.get(0);
        Map<String, Object> version = jdbc.queryForMap("""
                select definition, scenarios::text as scenarios, files_hash, bundle from adm_screen_version
                where screen = ? and version = ?""", first.subject(), first.version());
        Set<String> names = new LinkedHashSet<>();
        items.forEach(item -> names.add(item.name()));
        // The stored version is served as the draft for the test browser, so the draft itself does not matter.
        synchronized (screenPages) {
            return screenPages.withCandidate(first.subject(), (String) version.get("definition"),
                    (String) version.get("bundle"), () -> screens.run(first.subject(), (String) version.get("scenarios"),
                            (String) version.get("files_hash"), names, "manual", startedBy));
        }
    }

    /** A suite, requirement or release run, with its cases' outcomes through its child runs. */
    Map<String, Object> batch(long id) {
        Map<String, Object> run = new LinkedHashMap<>(jdbc.queryForList("""
                        select id, target_kind, target, suite_revision as "suiteRevision", state, outcome, passed, failed,
                               skipped, started_by, retry_of as "retryOf", created_at::text as created_at,
                               finished_at::text as finished_at, manifest::text as manifest,
                               uncovered::text as uncovered, problems::text as problems
                        from adm_test_batch where id = ?""", id)
                .stream().findFirst().orElseThrow(() -> notFound("no test run " + id)));
        run.put("manifest", manifest((String) run.get("manifest")));
        run.put("uncovered", read((String) run.get("uncovered")));
        run.put("problems", read((String) run.get("problems")));
        run.put("runs", jdbc.queryForList("select run_id from adm_test_batch_run where batch_id = ? order by run_id",
                Long.class, id));
        return run;
    }

    private List<Item> manifest(String text) {
        try {
            return json.readValue(text, new TypeReference<List<Item>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Map<String, Number>> pins(String text) {
        try {
            return json.readValue(text, new TypeReference<List<Map<String, Number>>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Object read(String text) {
        try {
            return json.readValue(text, Object.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String write(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
