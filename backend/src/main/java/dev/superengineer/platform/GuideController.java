package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.conflict;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The user guide's pages (docs/admin-information-architecture.md, section 4). Written through MCP, read by the admin
 * app. A page is out of date when a requirement it names has a newer version or was dropped.
 */
@RestController
@RequestMapping("/api/docs")
class GuideController {

    record Page(String code, String title, String module, Integer position, String body, List<String> requirements,
            Integer expectedVersion, String reason) {}

    record Removal(String reason) {}

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{1,59}");
    private static final int MAX_BODY = 100_000;

    /** The latest version of each page that is not removed, with what of its requirements has changed since. */
    private static final String PAGES = """
            select p.code, v.version, v.title, m.code as module, v.position, v.requirements::text as requirements,
                   v.created_at::text as updated_at,
                   (select to_jsonb(coalesce(array_agg(e.key order by e.key), '{}'))::text
                    from jsonb_each_text(v.requirements) e
                    left join req_item_current i on i.code = e.key
                    where i.code is null or i.status = 'dropped' or i.version <> e.value::int) as changed
            from adm_doc_page p
            join adm_doc_page_version v on v.page = p.code
                 and v.version = (select max(version) from adm_doc_page_version x where x.page = p.code)
            left join module m on m.id = v.module_id
            where p.removed_at is null""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ChangeLog changes;
    private final GitCopy git;
    private final ObjectMapper json = new ObjectMapper();

    GuideController(JdbcTemplate jdbc, PlatformTransactionManager transactions, ChangeLog changes, GitCopy git) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.changes = changes;
        this.git = git;
    }

    /**
     * The pages, without their text, and the functional requirements that are agreed and that no page names. A page's
     * status is "current" or "out of date".
     */
    @GetMapping
    Map<String, Object> list() {
        List<Map<String, Object>> pages = jdbc.queryForList(PAGES + " order by v.position, p.code");
        pages.forEach(this::read);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("pages", pages);
        answer.put("missing", jdbc.queryForList("""
                select i.code, i.title, m.code as module, r.code as release from req_item_current i
                left join module m on m.id = i.module_id
                left join req_release r on r.id = i.release_id
                where i.type = 'functional_requirement' and i.status = 'agreed' and not exists (
                    select 1 from adm_doc_page p join adm_doc_page_version v on v.page = p.code
                        and v.version = (select max(version) from adm_doc_page_version x where x.page = p.code)
                    where p.removed_at is null and jsonb_exists(v.requirements, i.code))
                order by i.code"""));
        return answer;
    }

    @GetMapping("/{code}")
    Map<String, Object> get(@PathVariable String code) {
        Map<String, Object> page = jdbc.queryForList(PAGES + " and p.code = ?", code).stream().findFirst()
                .orElseThrow(() -> notFound("no guide page '" + code + "'"));
        read(page);
        page.put("body", jdbc.queryForObject("select body from adm_doc_page_version where page = ? and version = ?",
                String.class, code, page.get("version")));
        return page;
    }

    private void read(Map<String, Object> page) {
        try {
            page.put("requirements", json.readValue((String) page.get("requirements"), Map.class));
            List<?> changed = json.readValue((String) page.get("changed"), List.class);
            page.put("changed", changed);
            page.put("status", changed.isEmpty() ? "current" : "out of date");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Creates a page, or saves its next version. What is left out of a change stays; the requirements are recorded at
     * the versions they have now, so saving a page again says it was checked against them.
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> save(@RequestBody Page page) {
        String code = page.code();
        if (code == null || !CODE.matcher(code).matches()) {
            throw bad("code is 2 to 60 lower case letters, digits and hyphens, starting with a letter");
        }
        if (page.title() != null && (page.title().isBlank() || page.title().length() > 120)) {
            throw bad("title is 1 to 120 characters");
        }
        if (page.body() != null && (page.body().isBlank() || page.body().length() > MAX_BODY)) {
            throw bad("body is Markdown of up to " + MAX_BODY + " characters");
        }
        Map<String, Object> saved = transaction.execute(status -> {
            changes.reason(page.reason());
            jdbc.execute("lock table adm_doc_page in exclusive mode");
            Map<String, Object> before = jdbc.queryForList("""
                    select version, title, module_id, position, body, requirements::text as requirements
                    from adm_doc_page_version where page = ? order by version desc limit 1""", code)
                    .stream().findFirst().orElse(null);
            boolean removed = !jdbc.queryForList("select 1 from adm_doc_page where code = ? and removed_at is not null",
                    code).isEmpty();
            if (before != null && !removed && !Objects.equals(page.expectedVersion(), before.get("version"))) {
                throw conflict("expectedVersion must be the page's version, " + before.get("version")
                        + ": read it with doc_get");
            }
            if (before == null && (page.title() == null || page.body() == null || page.requirements() == null)) {
                throw bad("a new page needs a title, a body and the requirements it explains");
            }
            if (before == null) {
                jdbc.update("insert into adm_doc_page (code) values (?)", code);
            } else if (removed) {
                jdbc.update("update adm_doc_page set removed_at = null where code = ?", code);
            }
            List<String> codes = page.requirements() != null ? new ArrayList<>(new LinkedHashSet<>(page.requirements()))
                    : new ArrayList<>(codes((String) before.get("requirements")));
            if (codes.isEmpty() || codes.size() > 100) {
                throw bad("requirements is 1 to 100 codes of the requirements the page explains");
            }
            Map<String, Integer> versions = new LinkedHashMap<>();
            for (String each : codes) {
                versions.put(each, jdbc.queryForList(
                                "select version from req_item_current where code = ? and status <> 'dropped' and type <> 'role'",
                                Integer.class, each).stream().findFirst()
                        .orElseThrow(() -> bad("not a requirement a page can explain (unknown, dropped or a role): " + each)));
            }
            Long module = before == null ? null : (Long) before.get("module_id");
            if (page.module() != null) {
                module = page.module().isBlank() ? null
                        : jdbc.queryForList("select id from module where code = ?", Long.class, page.module()).stream()
                                .findFirst().orElseThrow(() -> bad("no module '" + page.module() + "'"));
            }
            int position = page.position() != null ? page.position() : before != null ? (int) before.get("position")
                    : jdbc.queryForObject("select coalesce(max(position), 0) + 1 from adm_doc_page_version", Integer.class);
            int version = before == null ? 1 : (int) before.get("version") + 1;
            try {
                jdbc.update("""
                        insert into adm_doc_page_version (page, version, title, module_id, position, body, requirements, reason)
                        values (?, ?, ?, ?, ?, ?, ?::jsonb, ?)""", code, version,
                        page.title() != null ? page.title().strip() : before.get("title"), module, position,
                        page.body() != null ? page.body() : before.get("body"), json.writeValueAsString(versions),
                        page.reason());
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
            return Map.of("code", code, "version", version, "requirements", versions);
        });
        git.update();
        return saved;
    }

    @PostMapping(path = "/{code}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> remove(@PathVariable String code, @RequestBody Removal removal) {
        transaction.executeWithoutResult(status -> {
            changes.reason(removal.reason());
            if (jdbc.update("update adm_doc_page set removed_at = now() where code = ? and removed_at is null", code) == 0) {
                throw notFound("no guide page '" + code + "'");
            }
        });
        git.update();
        return Map.of("code", code, "change", "removed; its versions are kept");
    }

    private java.util.Set<String> codes(String requirements) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> read = json.readValue(requirements, LinkedHashMap.class);
            return read.keySet();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
