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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The user guide's pages (docs/admin-information-architecture.md, section 4). Written through MCP, read by the admin
 * app. A page is out of date when a requirement it names has a newer version or was dropped.
 *
 * <p>A page has text in the main language and, optionally, translations, each with versions of its own. A translation
 * is behind when the main title or text differs from that of the version it was made from.
 */
@RestController
@RequestMapping("/api/docs")
class GuideController {

    record Page(String code, String title, String module, Integer position, String body, List<String> requirements,
            Integer expectedVersion, String reason, String language, Integer sourceVersion) {}

    record Removal(String reason) {}

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{1,59}");
    private static final int MAX_BODY = 100_000;

    /** The latest version in the main language of each page that is not removed, with what of its requirements has changed since. */
    private static final String PAGES = """
            select p.code, v.version, v.title, m.code as module, v.position, v.requirements::text as requirements,
                   v.created_at::text as updated_at, v.created_at::text as created_at, v.reason,
                   (select to_jsonb(coalesce(array_agg(e.key order by e.key), '{}'))::text
                    from jsonb_each_text(v.requirements) e
                    left join req_item_current i on i.code = e.key
                    where i.code is null or i.status = 'dropped' or i.version <> e.value::int) as changed
            from adm_doc_page p
            join adm_doc_page_version v on v.page = p.code
                 and v.language = (select code from adm_doc_language where main)
                 and v.version = (select max(version) from adm_doc_page_version x
                                  where x.page = p.code and x.language = v.language)
            left join module m on m.id = v.module_id
            where p.removed_at is null""";

    /** The latest version of each translation, with whether the main text has changed since it was made. */
    private static final String TRANSLATIONS = """
            select t.page, t.language, t.version, t.title,
                   (s.title <> c.title or s.body <> c.body) as behind
            from (select distinct on (page, language) * from adm_doc_page_version
                  where language <> (select code from adm_doc_language where main) order by page, language, version desc) t
            join (select distinct on (page) * from adm_doc_page_version
                  where language = (select code from adm_doc_language where main) order by page, version desc) c on c.page = t.page
            join adm_doc_page_version s on s.page = t.page and s.language = c.language and s.version = t.source_version""";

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
     * The languages, the pages without their text, and the functional requirements that are agreed and that no page
     * names. A page's status is "current" or "out of date"; a translation's is "current" or "behind".
     */
    @GetMapping
    Map<String, Object> list() {
        List<Map<String, Object>> pages = jdbc.queryForList(PAGES + " order by v.position, p.code");
        Map<Object, Map<Object, Object>> translations = new LinkedHashMap<>();
        jdbc.queryForList(TRANSLATIONS).forEach(t -> translations
                .computeIfAbsent(t.get("page"), key -> new LinkedHashMap<>())
                .put(t.get("language"), Map.of("version", t.get("version"), "title", t.get("title"),
                        "status", (boolean) t.get("behind") ? "behind" : "current")));
        pages.forEach(page -> {
            read(page);
            page.put("translations", translations.getOrDefault(page.get("code"), Map.of()));
        });
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("languages", jdbc.queryForList("select code, name, main from adm_doc_language order by position"));
        answer.put("pages", pages);
        answer.put("missing", jdbc.queryForList("""
                select i.code, i.title, m.code as module, r.code as release from req_item_current i
                left join module m on m.id = i.module_id
                left join req_release r on r.id = i.release_id
                where i.type = 'functional_requirement' and i.status = 'agreed' and not exists (
                    select 1 from adm_doc_page p join adm_doc_page_version v on v.page = p.code
                        and v.language = (select code from adm_doc_language where main)
                        and v.version = (select max(version) from adm_doc_page_version x
                                         where x.page = p.code and x.language = v.language)
                    where p.removed_at is null and jsonb_exists(v.requirements, i.code))
                order by i.code"""));
        return answer;
    }

    /** The pages, not removed, whose title or text in one language has {@code text} in it, whatever the case. Up to 50. */
    @GetMapping(params = "text")
    List<Map<String, Object>> search(@RequestParam String text, @RequestParam(required = false) String language) {
        if (text.isBlank() || text.length() > 200) {
            throw bad("search needs 1 to 200 characters");
        }
        String in = language(language);
        return jdbc.queryForList("""
                select p.code, v.title, m.code as module, v.version,
                       substr(v.body, greatest(1, strpos(lower(v.body), lower(?)) - 60), 200) as excerpt
                from adm_doc_page p
                join adm_doc_page_version v on v.page = p.code and v.language = ?
                     and v.version = (select max(version) from adm_doc_page_version x
                                      where x.page = p.code and x.language = v.language)
                join adm_doc_page_version c on c.page = p.code
                     and c.language = (select code from adm_doc_language where main)
                     and c.version = (select max(version) from adm_doc_page_version x
                                      where x.page = p.code and x.language = c.language)
                left join module m on m.id = c.module_id
                where p.removed_at is null
                  and (strpos(lower(v.title), lower(?)) > 0 or strpos(lower(v.body), lower(?)) > 0)
                order by c.position, p.code limit 50""", text, in, text, text);
    }

    /**
     * The page in one language, the main one when none is named. As it is now, it comes with the page's status; with
     * {@code version}, as that version was saved, without one.
     */
    @GetMapping("/{code}")
    Map<String, Object> get(@PathVariable String code, @RequestParam(required = false) Integer version,
            @RequestParam(required = false) String language) {
        String in = language(language);
        if (version != null) {
            Map<String, Object> old = saved(code, in, version).stream().findFirst().orElseThrow(
                    () -> notFound("guide page '" + code + "' has no version " + version + " in '" + in + "'"));
            old.put("body", body(code, in, version));
            return old;
        }
        Map<String, Object> page = jdbc.queryForList(PAGES + " and p.code = ?", code).stream().findFirst()
                .orElseThrow(() -> notFound("no guide page '" + code + "'"));
        read(page);
        page.put("language", in);
        if (!in.equals(mainLanguage())) {
            Map<String, Object> translation = saved(code, in, null).stream().findFirst()
                    .orElseThrow(() -> notFound("guide page '" + code + "' is not translated into '" + in + "'"));
            page.put("main_version", page.get("version"));
            for (String field : List.of("version", "title", "reason", "created_at", "source_version")) {
                page.put(field, translation.get(field));
            }
            page.put("updated_at", translation.get("created_at"));
            page.put("translation", Boolean.TRUE.equals(jdbc.queryForObject(
                    "select behind from (" + TRANSLATIONS + ") t where page = ? and language = ?", Boolean.class, code, in))
                    ? "behind" : "current");
        }
        page.put("body", body(code, in, page.get("version")));
        return page;
    }

    /** The saved versions in one language of a page that is not removed, newest first, without their text. */
    @GetMapping("/{code}/versions")
    List<Map<String, Object>> versions(@PathVariable String code, @RequestParam(required = false) String language) {
        List<Map<String, Object>> versions = saved(code, language(language), null);
        if (versions.isEmpty()) {
            throw notFound("no such guide page: " + code);
        }
        return versions;
    }

    private List<Map<String, Object>> saved(String code, String language, Integer version) {
        List<Map<String, Object>> versions = jdbc.queryForList("""
                select p.code, v.language, v.version, v.title, m.code as module, v.position,
                       v.requirements::text as requirements, v.source_version, v.reason, v.created_at::text as created_at
                from adm_doc_page p
                join adm_doc_page_version v on v.page = p.code and v.language = ?
                left join module m on m.id = v.module_id
                where p.removed_at is null and p.code = ? and v.version = coalesce(?::int, v.version)
                order by v.version desc""", language, code, version);
        versions.forEach(this::requirements);
        return versions;
    }

    private String body(String code, String language, Object version) {
        return jdbc.queryForObject("select body from adm_doc_page_version where page = ? and language = ? and version = ?",
                String.class, code, language, version);
    }

    private String mainLanguage() {
        return jdbc.queryForObject("select code from adm_doc_language where main", String.class);
    }

    /** The language named, or the main one. */
    private String language(String code) {
        if (code == null || code.isBlank()) {
            return mainLanguage();
        }
        if (jdbc.queryForList("select 1 from adm_doc_language where code = ?", code).isEmpty()) {
            throw bad("no language '" + code + "': the guide has " + String.join(", ",
                    jdbc.queryForList("select code from adm_doc_language order by position", String.class)));
        }
        return code;
    }

    private void requirements(Map<String, Object> row) {
        try {
            row.put("requirements", json.readValue((String) row.get("requirements"), Map.class));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private void read(Map<String, Object> page) {
        requirements(page);
        try {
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
        String in = language(page.language());
        if (!in.equals(mainLanguage())) {
            Map<String, Object> saved = transaction.execute(status -> translate(code, in, page));
            git.update();
            return saved;
        }
        if (page.sourceVersion() != null) {
            throw bad("sourceVersion belongs to a translation");
        }
        Map<String, Object> saved = transaction.execute(status -> {
            changes.reason(page.reason());
            jdbc.execute("lock table adm_doc_page in exclusive mode");
            Map<String, Object> before = jdbc.queryForList("""
                    select version, title, module_id, position, body, requirements::text as requirements
                    from adm_doc_page_version where page = ? and language = ? order by version desc limit 1""", code, in)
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
                        insert into adm_doc_page_version
                            (page, language, version, title, module_id, position, body, requirements, reason)
                        values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)""", code, in, version,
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

    /**
     * Saves the next version of a translation. It says which version of the main language it was made from (or was
     * checked against); module, order and requirements are the page's, and are not given here.
     */
    private Map<String, Object> translate(String code, String language, Page page) {
        if (page.module() != null || page.position() != null || page.requirements() != null) {
            throw bad("module, position and requirements belong to the main language: leave them out of a translation");
        }
        changes.reason(page.reason());
        jdbc.execute("lock table adm_doc_page in exclusive mode");
        Map<String, Object> main = jdbc.queryForList(PAGES + " and p.code = ?", code).stream().findFirst()
                .orElseThrow(() -> notFound("no guide page '" + code + "' to translate: save it in the main language first"));
        Map<String, Object> before = jdbc.queryForList("""
                select version, title, body from adm_doc_page_version
                where page = ? and language = ? order by version desc limit 1""", code, language)
                .stream().findFirst().orElse(null);
        if (before != null && !Objects.equals(page.expectedVersion(), before.get("version"))) {
            throw conflict("expectedVersion must be the translation's version, " + before.get("version")
                    + ": read it with doc_get");
        }
        if (before == null && (page.title() == null || page.body() == null)) {
            throw bad("a new translation needs a title and a body");
        }
        if (page.sourceVersion() == null || page.sourceVersion() < 1
                || page.sourceVersion() > (int) main.get("version")) {
            throw bad("sourceVersion is the main language version this was translated from, 1 to " + main.get("version"));
        }
        int version = before == null ? 1 : (int) before.get("version") + 1;
        jdbc.update("""
                insert into adm_doc_page_version
                    (page, language, version, title, position, body, requirements, reason, source_version)
                values (?, ?, ?, ?, ?, ?, '{}', ?, ?)""", code, language, version,
                page.title() != null ? page.title().strip() : before.get("title"), main.get("position"),
                page.body() != null ? page.body() : before.get("body"), page.reason(), page.sourceVersion());
        return Map.of("code", code, "language", language, "version", version, "sourceVersion", page.sourceVersion());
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
