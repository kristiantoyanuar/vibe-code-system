package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/modules")
class ModuleController {

    record ModuleChange(String code, String name, String parent, String reason) {}

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9-]{1,29}");

    private final JdbcTemplate jdbc;

    private final ChangeLog changes;

    ModuleController(JdbcTemplate jdbc, ChangeLog changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                select m.code, m.name, p.code as parent,
                       (select count(*) from req_item i where i.module_id = m.id) as requirements
                from module m left join module p on p.id = m.parent_id
                order by coalesce(p.code, m.code), p.code nulls first, m.code""");
    }

    /** Creates a module, or changes the name or parent of an existing one. An empty parent makes it top level. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody ModuleChange change) {
        String code = change.code();
        if (code == null || !CODE.matcher(code).matches() || code.equals("SHARED")) {
            throw bad("module code must be like FIN or FIN-GL: capitals, digits and hyphens. SHARED is reserved");
        }
        changes.reason(change.reason());
        jdbc.execute("lock table module in exclusive mode");
        Map<String, Object> current = jdbc.queryForList("select id, name, parent_id from module where code = ?", code)
                .stream().findFirst().orElse(null);

        String name = change.name() == null || change.name().isBlank()
                ? current == null ? null : (String) current.get("name")
                : change.name();
        if (name == null) {
            throw bad("a new module needs a name");
        }
        Long parentId = current == null ? null : (Long) current.get("parent_id");
        if (change.parent() != null) {
            parentId = change.parent().isBlank() ? null : parent(change.parent(), code);
        }

        if (current == null) {
            jdbc.update("insert into module (code, name, parent_id) values (?, ?, ?)", code, name, parentId);
        } else {
            jdbc.update("update module set name = ?, parent_id = ? where code = ?", name, parentId, code);
        }
        return Map.of("code", code, "name", name, "change", current == null ? "created" : "updated");
    }

    private Long parent(String parent, String code) {
        Map<String, Object> found = jdbc.queryForList("select id, parent_id from module where code = ?", parent)
                .stream().findFirst().orElseThrow(() -> bad("no such parent module: " + parent));
        Integer children = jdbc.queryForObject(
                "select count(*) from module c join module m on m.id = c.parent_id where m.code = ?",
                Integer.class, code);
        if (parent.equals(code) || found.get("parent_id") != null || children > 0) {
            throw bad("modules have two levels at most");
        }
        return (Long) found.get("id");
    }
}
