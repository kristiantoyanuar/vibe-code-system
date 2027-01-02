package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.*;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/documents")
class DocumentController {
    private static final String ROOT = "agent-instructions";
    private static final String META = "code, version, title, parent, position, archived, reason, created_at::text as created_at";
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{1,59}");
    private static final Pattern LINK = Pattern.compile("\\[[^\\]\\n]+\\]\\(doc:([a-z][a-z0-9-]{1,59})\\)");
    private final JdbcTemplate jdbc;
    private final ChangeLog changes;
    private final List<String> maintainers;
    private final int adminPort;

    DocumentController(JdbcTemplate jdbc, ChangeLog changes, @Value("${DOCUMENT_MAINTAINERS:}") String names,
            @Value("${admin.port:8082}") int adminPort) {
        this.jdbc = jdbc;
        this.changes = changes;
        this.maintainers = Arrays.stream(names.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        this.adminPort = adminPort;
    }

    @GetMapping
    List<Map<String, Object>> list(@RequestParam(required = false) String parent) {
        String sql = "select " + META + " from adm_document_current where not archived";
        String order = " order by position, code";
        return parent == null ? jdbc.queryForList(sql + order)
                : jdbc.queryForList(sql + " and parent = ?" + order, parent);
    }

    @GetMapping("/search")
    List<Map<String, Object>> search(@RequestParam String text) {
        if (text.isBlank() || text.length() > 200) throw bad("search needs 1 to 200 characters");
        return jdbc.queryForList("""
                with recursive tree as (
                    select code, title as path from adm_document_current where parent is null and not archived
                    union all
                    select d.code, t.path || ' / ' || d.title from adm_document_current d
                    join tree t on d.parent = t.code where not d.archived
                )
                select code, title, path, version,
                       substr(body, greatest(1, strpos(lower(body),lower(?))-60), 200) as excerpt
                from adm_document_current join tree using(code)
                where strpos(lower(title),lower(?)) > 0 or strpos(lower(body),lower(?)) > 0
                order by title, code limit 50
                """, text, text, text);
    }

    @GetMapping("/page/{code}")
    Map<String, Object> get(@PathVariable String code, @RequestParam(required = false) Integer version) {
        var rows = version == null
                ? jdbc.queryForList("select " + META + ", body from adm_document_current where code = ?", code)
                : jdbc.queryForList("select " + META + ", body from adm_document_revision where code = ? and version = ?", code, version);
        return rows.stream().findFirst().orElseThrow(() -> notFound("no such document revision: " + code));
    }

    @GetMapping("/page/{code}/versions")
    List<Map<String, Object>> versions(@PathVariable String code) {
        return jdbc.queryForList("select " + META +
                " from adm_document_revision where code = ? order by version desc", code);
    }

    private static String field(JsonNode input, String name, Map<String, Object> previous) {
        if (!input.has(name)) return (String) previous.get(name);
        if (!input.get(name).isTextual()) throw bad(name + " must be text");
        return input.get(name).textValue();
    }

    private static int number(JsonNode input, String name) {
        var value = input.path(name);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) throw bad(name + " must be an integer");
        return value.intValue();
    }

    private static Set<String> targets(String body) {
        Set<String> result = new HashSet<>();
        var links = LINK.matcher(body);
        while (links.find()) result.add(links.group(1));
        return result;
    }

    @PostMapping("/save")
    @Transactional
    public Map<String, Object> save(@RequestBody JsonNode input, HttpServletRequest request) {
        return write(input, request, false);
    }

    @PostMapping("/archive")
    @Transactional
    public Map<String, Object> archive(@RequestBody JsonNode input, HttpServletRequest request) {
        return write(input, request, true);
    }

    private Map<String, Object> write(JsonNode input, HttpServletRequest request, boolean archive) {
        // Only the internal MCP adapter supplies the authenticated caller. Admin is read-only.
        if (request.getLocalPort() == adminPort) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        String code = input.path("code").asText("");
        if (!CODE.matcher(code).matches()) throw bad("invalid document code");
        int expected = number(input, "expectedVersion");
        String reason = field(input, "reason", Map.of());
        changes.reason(reason);

        // Serialize moves and instruction edits with permission checks, including concurrent creates.
        jdbc.execute("select pg_advisory_xact_lock(hashtext('adm_document'))");
        Map<String, String> parents = new HashMap<>();
        jdbc.query("select code, parent from adm_document_current where not archived",
                (org.springframework.jdbc.core.RowCallbackHandler) row -> parents.put(row.getString(1), row.getString(2)));
        var protectedCodes = parents.containsKey(ROOT) ? targets((String) get(ROOT, null).get("body")) : Set.of();
        if ((ROOT.equals(code) || protectedCodes.contains(code)) &&
                !maintainers.contains(input.path("caller").asText(""))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "document maintainer required");
        }
        Map<String, Object> old = jdbc.queryForList("select " + META + ", body from adm_document_current where code = ?", code)
                .stream().findFirst().orElse(Map.of());
        int current = (int) old.getOrDefault("version", 0);
        if (expected != current) throw conflict("current version is " + current);
        if (Boolean.TRUE.equals(old.get("archived"))) throw conflict("document is archived");
        if (archive) {
            if (current == 0) throw notFound("unknown document");
            if (ROOT.equals(code) || protectedCodes.contains(code) || parents.containsValue(code))
                throw conflict("cannot archive instructions, designated guidance or a page with children");
        }
        JsonNode patch = archive ? com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode() : input;
        String title = field(patch, "title", old);
        String body = field(patch, "body", old);
        String parent = patch.path("parent").isNull() ? null : field(patch, "parent", old);
        int position = patch.has("position") ? number(patch, "position") : (int) old.getOrDefault("position", 0);
        if (title == null || title.isBlank() || title.length() > 160 || body == null || body.length() > 100000)
            throw bad("title (1–160 characters) and Markdown body (up to 100000 characters) required");
        if (parent != null && !parents.containsKey(parent)) throw bad("unknown parent");
        for (String ancestor = parent; ancestor != null; ancestor = parents.get(ancestor))
            if (code.equals(ancestor)) throw bad("circular parent");
        if (ROOT.equals(code)) {
            if (parent != null) throw bad("instructions must be a root page");
            var links = targets(body);
            if (links.contains(ROOT) || !parents.keySet().containsAll(links)) throw bad("invalid guidance target");
        }
        if (current == 0) jdbc.update("insert into adm_document(code) values (?)", code);
        return jdbc.queryForMap("""
                insert into adm_document_revision(code,version,title,body,parent,position,archived,reason)
                values (?,?,?,?,?,?,?,?) returning code,version,archived
                """, code, current + 1, title, body, parent, position, archive, reason);
    }
}
