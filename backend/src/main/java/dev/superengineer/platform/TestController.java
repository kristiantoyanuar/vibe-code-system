package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Test cases, suites, runs and where things stand, for the admin app's Test pages (which only read) and the test_ tools. */
@RestController
@RequestMapping("/api")
class TestController {

    private final JdbcTemplate jdbc;
    private final TestCatalog catalog;
    private final TestSuites suites;
    private final ObjectMapper json = new ObjectMapper();

    TestController(JdbcTemplate jdbc, TestCatalog catalog, TestSuites suites) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.suites = suites;
    }

    record SuiteSave(Long id, String name, String purpose, List<Long> cases, Integer expectedRevision, Boolean archive,
            String reason) {}

    record Publish(Integer expectedRevision, Integer fromRevision) {}

    record Start(Long suite, Integer revision, String code, String release, Long retryOf, String requestKey,
            String startedBy) {}

    @GetMapping("/test-suites")
    List<Map<String, Object>> suiteList(@RequestParam(defaultValue = "false") boolean archived) {
        return suites.suites(archived);
    }

    @GetMapping("/test-suites/{id}")
    Map<String, Object> suite(@PathVariable long id) {
        return suites.suite(id);
    }

    @PostMapping(path = "/test-suites", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> save(@RequestBody SuiteSave change) {
        return suites.save(change.id(), change.name(), change.purpose(), change.cases(), change.expectedRevision(),
                Boolean.TRUE.equals(change.archive()), change.reason());
    }

    @PostMapping(path = "/test-suites/{id}/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> publish(@PathVariable long id, @RequestBody Publish request) {
        return suites.publish(id, request.expectedRevision(), request.fromRevision());
    }

    /** Asks for a run of a suite, a requirement or a release, or runs an earlier one's cases again. */
    @PostMapping(path = "/test-runs", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> start(@RequestBody Start request) {
        List<String> scope = request.code() == null && request.release() == null ? List.of()
                : scope(request.code(), request.release());
        return suites.start(request.suite(), request.revision(), request.code(), request.release(), request.retryOf(),
                request.requestKey(), request.startedBy(), scope);
    }

    /**
     * The cases of what runs now. Filters: subject (a service or screen), subjectKind, status (passed, failed, stale,
     * notrun), code (a requirement or criterion code the case names) and text.
     */
    @GetMapping("/test-cases")
    Map<String, Object> cases(@RequestParam(required = false) String subject,
            @RequestParam(required = false) String subjectKind, @RequestParam(required = false) String status,
            @RequestParam(required = false) String code, @RequestParam(required = false) String text) {
        String wanted = text == null ? null : text.toLowerCase();
        List<Map<String, Object>> found = catalog.cases().stream()
                .filter(c -> subject == null || subject.equals(c.get("subject")))
                .filter(c -> subjectKind == null || subjectKind.equals(c.get("subject_kind")))
                .filter(c -> status == null || status.equals(c.get("status")))
                .filter(c -> code == null || ((List<?>) c.get("proves")).contains(code))
                .filter(c -> wanted == null
                        || (c.get("name") + " " + c.get("subject")).toLowerCase().contains(wanted))
                .toList();
        return Map.of("cases", found, "errors", catalog.errors());
    }

    @GetMapping("/test-cases/{id}")
    Map<String, Object> one(@PathVariable long id) {
        return catalog.one(id);
    }

    /** Runs, newest first. before: only runs numbered below it. */
    @GetMapping("/test-runs")
    List<Map<String, Object>> runs(@RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > 200) {
            throw bad("limit is 1 to 200");
        }
        long below = before == null ? Long.MAX_VALUE : before;
        return jdbc.queryForList("""
                select * from (
                    select id, created_at::text as created_at, source, started_by, outcome, passed,
                           failed - skipped as failed, skipped, subject, subject_kind, version, 'done' as state
                    from (select r.*, coalesce(service, screen) as subject,
                                 case when screen is null then 'service' else 'screen' end as subject_kind,
                                 (select count(*)::int from adm_test_result t
                                  where t.run_id = r.id and t.outcome = 'skipped') as skipped
                          from adm_test_run r) single
                    where not exists (select 1 from adm_test_batch_run b where b.run_id = single.id)
                    union all
                    select id, created_at::text, 'manual', started_by, outcome, passed, failed, skipped, target,
                           target_kind, suite_revision, state
                    from adm_test_batch) runs
                where id < ? order by id desc limit ?""", below, limit);
    }

    /** One run with every result and, for a scenario, its steps. */
    @GetMapping("/test-runs/{id}")
    Map<String, Object> run(@PathVariable long id) {
        if (!jdbc.queryForList("select 1 from adm_test_batch where id = ?", id).isEmpty()) {
            Map<String, Object> batch = suites.batch(id);
            batch.put("children", ((List<?>) batch.get("runs")).stream().map(child -> run(((Number) child).longValue()))
                    .toList());
            return batch;
        }
        Map<String, Object> run = new LinkedHashMap<>(jdbc.queryForList("""
                        select id, created_at::text as created_at, source, started_by, outcome, passed, failed, duration_ms,
                               coalesce(service, screen) as subject,
                               case when screen is null then 'service' else 'screen' end as subject_kind, version
                        from adm_test_run where id = ?""", id)
                .stream().findFirst().orElseThrow(() -> notFound("no test run " + id)));
        List<Map<String, Object>> results = jdbc.queryForList("""
                select name, kind, outcome, message, adhoc, duration_ms, to_jsonb(proves)::text as proves,
                       detail::text as detail
                from adm_test_result where run_id = ? order by seq""", id);
        for (Map<String, Object> result : results) {
            result.put("proves", parse((String) result.get("proves")));
            result.put("steps", parse((String) result.remove("detail")));
        }
        run.put("results", results);
        return run;
    }

    /**
     * The latest results for a requirement code, a release or a service or screen: what failed, what is stale, what has
     * never run and which criteria have no case at all.
     */
    @GetMapping("/test-status")
    Map<String, Object> status(@RequestParam(required = false) String code,
            @RequestParam(required = false) String release, @RequestParam(required = false) String subject) {
        if ((code == null ? 0 : 1) + (release == null ? 0 : 1) + (subject == null ? 0 : 1) != 1) {
            throw bad("give one of code, release or subject");
        }
        List<Map<String, Object>> cases = catalog.cases();
        Set<String> wanted = new LinkedHashSet<>();
        Map<String, Object> answer = new LinkedHashMap<>();
        if (subject != null) {
            cases = cases.stream().filter(c -> subject.equals(c.get("subject"))).toList();
        } else {
            wanted.addAll(scope(code, release));
            cases = cases.stream()
                    .filter(c -> ((List<?>) c.get("proves")).stream().anyMatch(wanted::contains)).toList();
            Set<Object> named = new LinkedHashSet<>();
            cases.forEach(c -> named.addAll((List<?>) c.get("proves")));
            answer.put("uncovered", wanted.stream().filter(w -> !named.contains(w)).toList());
        }
        for (String status : List.of("failed", "stale", "notrun", "passed")) {
            answer.put(status, cases.stream().filter(c -> status.equals(c.get("status"))).toList());
        }
        return answer;
    }

    /**
     * The codes a test can prove for a requirement or a release: the functional requirements in it and the criteria
     * that verify them by an agreed link. A code of another kind stands for itself.
     */
    List<String> scope(String code, String release) {
        List<Map<String, Object>> roots = code != null
                ? jdbc.queryForList("select id, code, type from req_item_current where code = ? and status <> 'dropped'",
                        code)
                : jdbc.queryForList("""
                        select i.id, i.code, i.type from req_item_current i join req_release r on r.id = i.release_id
                        where r.code = ? and i.status <> 'dropped' and i.type = 'functional_requirement'
                        order by i.code""", release);
        if (code != null && roots.isEmpty()) {
            throw notFound("no such requirement: " + code);
        }
        if (release != null && jdbc.queryForList("select 1 from req_release where code = ?", release).isEmpty()) {
            throw notFound("no such release: " + release);
        }
        Set<String> codes = new LinkedHashSet<>();
        for (Map<String, Object> root : roots) {
            codes.add((String) root.get("code"));
            codes.addAll(jdbc.queryForList("""
                    select f.code from req_link_current l join req_item_current f on f.id = l.from_item
                    where l.to_item = ? and l.relation = 'verifies' and l.status = 'agreed' and f.status <> 'dropped'
                    order by f.code""", String.class, root.get("id")));
        }
        return new ArrayList<>(codes);
    }

    private Object parse(String text) {
        try {
            return text == null ? null : json.readValue(Objects.requireNonNull(text), Object.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
