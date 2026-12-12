package dev.superengineer.platform;

import java.util.LinkedHashMap;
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

    /** The newest result of each test of each service. Newest by run, then by place in the run. */
    private static final String LATEST = """
            with latest as (
                select distinct on (r.service, t.name, t.kind)
                       r.service, t.name, t.kind, t.outcome, t.message, t.proves, t.run_id,
                       r.created_at, r.version as run_version
                from adm_test_result t join adm_test_run r on r.id = t.run_id
                order by r.service, t.name, t.kind, t.run_id desc, t.seq desc)
            """;

    private final JdbcTemplate jdbc;

    TestCoverageController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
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
        answer.put("evidence", jdbc.queryForList(LATEST + """
                select p.code, l.service, l.name as test, l.kind, l.outcome, l.outcome = 'passed' as proof, l.message,
                       l.run_id, l.created_at::text as run_at, l.run_version, s.live_version,
                       coalesce(l.run_version = s.live_version, false) as on_live_version
                from latest l
                cross join unnest(l.proves) as p(code)
                join req_item_current i on i.code = p.code and i.status <> 'dropped'
                     and i.type in ('acceptance_criterion', 'functional_requirement')
                left join adm_service s on s.name = l.service
                order by p.code, l.service, l.name, l.kind"""));
        // Latest results that did not pass and name no code (a failed result is stored without its codes).
        answer.put("unattributed", jdbc.queryForList(LATEST + """
                select l.service, l.name as test, l.kind, l.outcome, l.message, l.run_id, l.created_at::text as run_at,
                       l.run_version, s.live_version,
                       coalesce(l.run_version = s.live_version, false) as on_live_version
                from latest l left join adm_service s on s.name = l.service
                where l.outcome in ('failed', 'error') and cardinality(l.proves) = 0
                order by l.service, l.name, l.kind"""));
        answer.put("services", jdbc.queryForList("select name, live_version from adm_service order by name"));
        return answer;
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
