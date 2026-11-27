package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Versioned data model and BPMN documents. BPMN is checked when saved; nothing runs it yet. */
@RestController
@RequestMapping("/api/definitions")
class DefinitionController {

    record NewDefinition(String content, String note) {}

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,49}");
    private static final Set<String> TYPES = Set.of("data_model", "bpmn");
    private static final int MAX_CONTENT = 500_000;

    private final JdbcTemplate jdbc;

    DefinitionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                select type, name, max(version) as latest_version from adm_definition
                group by type, name order by type, name""");
    }

    @PostMapping(path = "/{type}/{name}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Map<String, Object> save(@PathVariable String type, @PathVariable String name,
            @RequestBody NewDefinition request) {
        if (!TYPES.contains(type)) {
            throw bad("type must be data_model or bpmn; requirements are saved as items");
        }
        if (!NAME.matcher(name).matches()) {
            throw bad("name must be 2 to 50 characters: lower case letters, digits and hyphens, starting with a letter");
        }
        String content = request.content();
        if (content == null || content.isBlank() || content.length() > MAX_CONTENT) {
            throw bad("content is required, up to " + MAX_CONTENT + " characters");
        }
        boolean process = type.equals("bpmn");
        if (process && (request.note() == null || request.note().isBlank())) {
            throw bad("note is required: say what changed and why");
        }
        // So two saves cannot take the same version number.
        jdbc.execute("lock table adm_definition in exclusive mode");
        Integer version = jdbc.queryForObject(
                "select coalesce(max(version), 0) + 1 from adm_definition where type = ? and name = ?",
                Integer.class, type, name);
        if (process) {
            try {
                ProcessReader.read(name, version, content);
            } catch (ProcessReader.Refused refused) {
                throw bad(refused.getMessage());
            }
        }
        jdbc.update("insert into adm_definition (type, name, version, content, note) values (?, ?, ?, ?, ?)",
                type, name, version, content, request.note() == null ? "" : request.note());
        return Map.of("type", type, "name", name, "version", version);
    }

    @GetMapping("/{type}/{name}")
    Map<String, Object> get(@PathVariable String type, @PathVariable String name,
            @RequestParam(required = false) Integer version) {
        return jdbc.queryForList("""
                select type, name, version, note, content, created_at::text as created_at from adm_definition
                where type = ? and name = ? and version = coalesce(?, version)
                order by version desc limit 1""", type, name, version)
                .stream().findFirst()
                .orElseThrow(() -> notFound("no such definition or version"));
    }

    @GetMapping("/{type}/{name}/versions")
    List<Map<String, Object>> versions(@PathVariable String type, @PathVariable String name) {
        List<Map<String, Object>> versions = jdbc.queryForList("""
                select version, note, created_at::text as created_at from adm_definition
                where type = ? and name = ? order by version""", type, name);
        if (versions.isEmpty()) {
            throw notFound("no such definition");
        }
        return versions;
    }
}
