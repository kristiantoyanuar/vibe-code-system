package dev.superengineer.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the admin app's Quality page reads (docs/test-coverage-design.md): the active acceptance criteria and functional
 * requirements, and the latest test result that names each. Read only. It states facts, not statuses: the rules that
 * turn them into passed, failed or stale are the page's. Reached as /admin-api/test-coverage, so only for an ADMIN.
 */
@RestController
@RequestMapping("/api/test-coverage")
class TestCoverageController {

    private static final String ITEMS = """
            select i.code, i.title, i.type, m.code as module, m.name as module_name, p.code as module_parent,
                   r.code as release, i.priority%s
            from req_item_current i
            left join module m on m.id = i.module_id
            left join module p on p.id = m.parent_id
            left join req_release r on r.id = i.release_id
            where i.type = ? and i.status <> 'dropped'
            order by i.code""";

    /**
     * The newest result of each test of each service or screen (V20: a run belongs to one or the other). Newest by run,
     * then by place in the run. {@code service} is the subject's name, {@code subject_kind} says which kind it is, and
     * {@code subjects} (the services and screens with the version that runs) is what a result is joined to.
     */
    private static final String LATEST = """
            with latest as (
                select distinct on (subject_kind, subject, t.name, t.kind)
                       case when r.screen is null then 'service' else 'screen' end as subject_kind,
                       coalesce(r.service, r.screen) as subject,
                       t.name, t.kind, t.outcome, t.message, t.proves, t.duration_ms, t.detail, t.run_id,
                       r.created_at, r.version as run_version, r.files_hash, r.source as run_source
                from adm_test_result t join adm_test_run r on r.id = t.run_id
                where not t.adhoc and t.run_id not in (select run_id from adm_test_batch_run where not on_live)
                order by subject_kind, subject, t.name, t.kind, t.run_id desc, t.seq desc),
            subjects as (
                select 'service' as subject_kind, name, live_version from adm_service
                union all select 'screen', name, live_version from adm_screen)
            """;

    /** How many results of one test the by-suite view shows, newest first. */
    private static final int HISTORY = 10;

    private final JdbcTemplate jdbc;
    private final ServiceTester tester;
    private final ScreenTester screens;
    private final ObjectMapper json = new ObjectMapper();

    TestCoverageController(JdbcTemplate jdbc, ServiceTester tester, ScreenTester screens) {
        this.jdbc = jdbc;
        this.tester = tester;
        this.screens = screens;
    }

    @GetMapping
    @Transactional(readOnly = true)
    Map<String, Object> get() {
        Map<String, Object> answer = new LinkedHashMap<>();
        // A criterion names the requirements it verifies through agreed links to active requirements only.
        answer.put("criteria", jdbc.queryForList(ITEMS.formatted("""
                ,
                       array(select t.code from req_link_current l join req_item_current t on t.id = l.to_item
                             where l.from_item = i.id and l.relation = 'verifies' and l.status = 'agreed'
                               and t.status <> 'dropped' order by t.code) as verifies"""),
                "acceptance_criterion").stream().map(TestCoverageController::listed).toList());
        answer.put("requirements", jdbc.queryForList(ITEMS.formatted(""), "functional_requirement"));
        // One row per code a latest result names. Only outcome 'passed' is proof; the others are returned so that a
        // failure can be shown against the code. A draft run that matches no deployed version has no version: stale.
        answer.put("evidence", live(jdbc.queryForList(LATEST + """
                select p.code, l.subject as service, l.subject_kind, l.name as test, l.kind, l.outcome,
                       l.outcome = 'passed' as proof, l.message,
                       l.run_id, l.created_at::text as run_at, l.run_version, l.run_source, l.files_hash, s.live_version
                from latest l
                cross join unnest(l.proves) as p(code)
                join req_item_current i on i.code = p.code and i.status <> 'dropped'
                     and i.type in ('acceptance_criterion', 'functional_requirement')
                left join subjects s on s.name = l.subject and s.subject_kind = l.subject_kind
                order by p.code, l.subject_kind, l.subject, l.name, l.kind""")));
        // Latest results that did not pass and name no code (a failed result is stored without its codes).
        answer.put("unattributed", live(jdbc.queryForList(LATEST + """
                select l.subject as service, l.subject_kind, l.name as test, l.kind, l.outcome, l.message, l.run_id,
                       l.created_at::text as run_at, l.run_version, l.run_source, l.files_hash, s.live_version
                from latest l left join subjects s on s.name = l.subject and s.subject_kind = l.subject_kind
                where l.outcome in ('failed', 'error') and cardinality(l.proves) = 0
                order by l.subject_kind, l.subject, l.name, l.kind""")));
        answer.put("suites", suites());
        answer.put("catalog", catalog());
        answer.put("services", jdbc.queryForList("select name, live_version from adm_service order by name"));
        answer.put("screens", jdbc.queryForList("select name, live_version from adm_screen order by name"));
        return answer;
    }

    /**
     * Every test that has a result, with its latest result in full (message, the codes it names, the steps of a
     * scenario from adm_test_result.detail; java tests and the logs have no detail stored) and the outcomes of its
     * last {@value #HISTORY} runs, newest first. The page groups them by service.
     */
    private List<Map<String, Object>> suites() {
        List<Map<String, Object>> suites = new ArrayList<>();
        Map<String, Map<String, Object>> byKey = new LinkedHashMap<>();
        for (Map<String, Object> row : live(jdbc.queryForList(LATEST + """
                select l.subject as service, l.subject_kind, l.name as test, l.kind, l.outcome, l.message, l.duration_ms,
                       to_jsonb(l.proves)::text as proves, l.detail::text as detail, l.run_id,
                       l.created_at::text as run_at, l.run_version, l.run_source, l.files_hash, s.live_version
                from latest l left join subjects s on s.name = l.subject and s.subject_kind = l.subject_kind
                order by l.subject_kind, l.subject, l.name, l.kind"""))) {
            Map<String, Object> suite = new LinkedHashMap<>(row);
            suite.put("proves", parse((String) row.get("proves")));
            suite.put("steps", parse((String) row.remove("detail")));
            suite.remove("detail");
            suite.put("history", new ArrayList<Map<String, Object>>());
            byKey.put(key(row), suite);
            suites.add(suite);
        }
        // Newest first: by run, then by place in the run, as for the latest result.
        for (Map<String, Object> row : live(jdbc.queryForList("""
                select * from (
                    select coalesce(r.service, r.screen) as service,
                           case when r.screen is null then 'service' else 'screen' end as subject_kind,
                           t.name as test, t.kind, t.outcome, t.run_id, r.created_at::text as run_at,
                           r.version as run_version, r.source as run_source, r.files_hash,
                           row_number() over (partition by r.service, r.screen, t.name, t.kind
                                              order by t.run_id desc, t.seq desc) as n
                    from adm_test_result t join adm_test_run r on r.id = t.run_id
                    where not t.adhoc) x
                where n <= ?
                order by subject_kind, service, test, kind, n""", HISTORY))) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> history = (List<Map<String, Object>>) byKey.get(key(row)).get("history");
            Map<String, Object> entry = new LinkedHashMap<>(row);
            entry.keySet().removeAll(List.of("service", "subject_kind", "test", "kind", "n"));
            history.add(entry);
        }
        return suites;
    }

    private static String key(Map<String, Object> row) {
        return row.get("subject_kind") + "\u0000" + row.get("service") + "\u0000" + row.get("test") + "\u0000" + row.get("kind");
    }

    /**
     * The fingerprint of what each service's or screen's live version holds, by "kind:name". A service's is
     * ServiceTester.hash of its files, computed again; a screen's is the {@code files_hash} stored with the version
     * (its page and its scenarios). Something not running has none.
     */
    private Map<String, String> liveHashes() {
        Map<String, String> hashes = new LinkedHashMap<>();
        jdbc.query("""
                select s.name, v.files::text as files
                from adm_service s join adm_service_version v on v.service = s.name and v.version = s.live_version""",
                row -> {
                    hashes.put("service:" + row.getString("name"),
                            ServiceTester.hash(ServiceHost.files(row.getString("files"))));
                });
        jdbc.query("""
                select s.name, v.files_hash
                from adm_screen s join adm_screen_version v on v.screen = s.name and v.version = s.live_version""",
                row -> {
                    hashes.put("screen:" + row.getString("name"), row.getString("files_hash"));
                });
        return hashes;
    }

    /**
     * Says whether each run was on the live version: its files are the live version's files. The hash is compared, not
     * the version number, so the run of a deploy's gate (made before the version existed, so it has none) counts, and
     * so does a manual run of a draft that equals what runs. The hash itself is not returned.
     */
    private List<Map<String, Object>> live(List<Map<String, Object>> rows) {
        Map<String, String> hashes = liveHashes();
        for (Map<String, Object> row : rows) {
            Object hash = row.remove("files_hash");
            row.put("on_live_version", hash != null
                    && hash.equals(hashes.get(row.get("subject_kind") + ":" + row.get("service"))));
        }
        return rows;
    }

    /**
     * What the live version of each service has stored as scenarios (tests/*.json): the name and the codes it names.
     * The page shows "not run" for a catalogued scenario that has no result at all. Java tests are not listed: they are
     * known only when they run.
     */
    private List<Map<String, Object>> catalog() {
        List<Map<String, Object>> catalog = new ArrayList<>();
        jdbc.query("""
                select s.name, s.live_version, v.files::text as files
                from adm_service s join adm_service_version v on v.service = s.name and v.version = s.live_version
                order by s.name""", row -> {
            for (Map<String, Object> entry : tester.catalog(ServiceHost.files(row.getString("files")))) {
                Map<String, Object> listed = new LinkedHashMap<>();
                listed.put("service", row.getString("name"));
                listed.put("subject_kind", "service");
                listed.put("test", entry.get("test"));
                listed.put("kind", entry.get("kind"));
                listed.put("file", entry.get("file"));
                listed.put("proves", entry.get("proves"));
                listed.put("live_version", row.getInt("live_version"));
                catalog.add(listed);
            }
        });
        // The stored scenarios of each screen's live version: tests/<name>.json, named by their file.
        jdbc.query("""
                select s.name, s.live_version, v.scenarios::text as scenarios
                from adm_screen s join adm_screen_version v on v.screen = s.name and v.version = s.live_version
                order by s.name""", row -> {
            String screen = row.getString("name");
            int live = row.getInt("live_version");
            screens.stored(row.getString("scenarios")).forEach((test, text) -> {
                Map<String, Object> listed = new LinkedHashMap<>();
                listed.put("service", screen);
                listed.put("subject_kind", "screen");
                listed.put("test", test);
                listed.put("kind", "scenario");
                listed.put("file", "tests/" + test + ".json");
                List<String> proves = new ArrayList<>();
                try {
                    json.readTree(text).path("proves").forEach(code -> proves.add(code.asText()));
                } catch (java.io.IOException e) {
                    // Unreadable: it cannot be run either, and the gate says so.
                }
                listed.put("proves", proves);
                listed.put("live_version", live);
                catalog.add(listed);
            });
        });
        return catalog;
    }

    private Object parse(String text) {
        try {
            return text == null ? null : json.treeToValue(json.readTree(text), Object.class);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A SQL array comes back as a java.sql.Array; the page wants a list. */
    private static Map<String, Object> listed(Map<String, Object> row) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        try {
            copy.put("verifies", java.util.Arrays.asList((Object[]) ((java.sql.Array) row.get("verifies")).getArray()));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return copy;
    }
}
