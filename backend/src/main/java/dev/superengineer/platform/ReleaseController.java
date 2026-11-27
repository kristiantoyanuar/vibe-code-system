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

/** Delivery releases that requirements are planned for. */
@RestController
@RequestMapping("/api/releases")
class ReleaseController {

    record ReleaseChange(String code, String name, Integer position, String reason) {}

    private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9.-]{0,29}");

    private final JdbcTemplate jdbc;
    private final ChangeLog changes;

    ReleaseController(JdbcTemplate jdbc, ChangeLog changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                select r.code, r.name, r.position,
                       (select count(*) from req_item i where i.release_id = r.id) as requirements
                from req_release r order by r.position, r.code""");
    }

    /** Creates a release, or renames or reorders an existing one. A new one goes last unless placed. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody ReleaseChange change) {
        String code = change.code();
        if (code == null || !CODE.matcher(code).matches() || code.equals("NONE")) {
            throw bad("release code must be like R1 or 2027.1: capitals, digits, dots and hyphens. NONE is reserved");
        }
        changes.reason(change.reason());
        jdbc.execute("lock table req_release in exclusive mode");
        Map<String, Object> current = jdbc.queryForList("select name, position from req_release where code = ?", code)
                .stream().findFirst().orElse(null);

        String name = change.name() != null && !change.name().isBlank() ? change.name()
                : current == null ? null : (String) current.get("name");
        if (name == null) {
            throw bad("a new release needs a name");
        }
        Integer position = change.position() != null ? change.position()
                : current != null ? (Integer) current.get("position")
                : jdbc.queryForObject("select coalesce(max(position), 0) + 1 from req_release", Integer.class);

        if (current == null) {
            jdbc.update("insert into req_release (code, name, position) values (?, ?, ?)", code, name, position);
        } else {
            jdbc.update("update req_release set name = ?, position = ? where code = ?", name, position, code);
        }
        return Map.of("code", code, "name", name, "position", position,
                "change", current == null ? "created" : "updated");
    }
}
