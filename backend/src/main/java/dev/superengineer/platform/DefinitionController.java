package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Versioned BPMN documents. BPMN is checked when saved and loaded once the save commits. */
@RestController
@RequestMapping("/api/definitions")
class DefinitionController {

    record NewDefinition(String content, String note, List<String> requirements) {}

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,49}");
    private static final int MAX_CONTENT = 500_000;

    private final JdbcTemplate jdbc;

    private final ProcessRegistry processes;

    private final Implementations implementations;
    private final ChangeLog changes;
    private final GitCopy git;

    DefinitionController(JdbcTemplate jdbc, ProcessRegistry processes, Implementations implementations,
            ChangeLog changes, GitCopy git) {
        this.git = git;
        this.implementations = implementations;
        this.changes = changes;
        this.jdbc = jdbc;
        this.processes = processes;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                select type, name, max(version) as latest_version from adm_definition
                where type = 'bpmn' group by type, name order by name""");
    }

    @PostMapping(path = "/{type}/{name}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Map<String, Object> save(@PathVariable String type, @PathVariable String name,
            @RequestBody NewDefinition request) {
        if (!type.equals("bpmn")) {
            throw bad("type must be bpmn; requirements are saved as items and tables are changed by migrations");
        }
        if (!NAME.matcher(name).matches()) {
            throw bad("name must be 2 to 50 characters: lower case letters, digits and hyphens, starting with a letter");
        }
        String content = request.content();
        if (content == null || content.isBlank() || content.length() > MAX_CONTENT) {
            throw bad("content is required, up to " + MAX_CONTENT + " characters");
        }
        if ((request.note() == null || request.note().isBlank())) {
            throw bad("note is required: say what changed and why");
        }
        var targets = implementations.targets(request.requirements());
        changes.reason(request.note());
        // So two saves cannot take the same version number.
        jdbc.execute("lock table adm_definition in exclusive mode");
        Integer version = jdbc.queryForObject(
                "select coalesce(max(version), 0) + 1 from adm_definition where type = ? and name = ?",
                Integer.class, type, name);
        BpmnProcess built;
        try {
            built = processes.build(name, version, content);
        } catch (ProcessReader.Refused refused) {
            throw bad(refused.getMessage());
        }
        jdbc.update("insert into adm_definition (type, name, version, content, note) values (?, ?, ?, ?, ?)",
                type, name, version, content, request.note());
        implementations.record(targets, "process", name, version, request.note());
        // Not before: if the save rolls back, nothing may run on this version.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                processes.add(name, version, built);
                git.update();
            }
        });
        return Map.of("type", type, "name", name, "version", version);
    }

    @GetMapping("/{type}/{name}")
    Map<String, Object> get(@PathVariable String type, @PathVariable String name,
            @RequestParam(required = false) Integer version) {
        return jdbc.queryForList("""
                select type, name, version, note, content, created_at::text as created_at from adm_definition
                where type = ? and type = 'bpmn' and name = ? and version = coalesce(?, version)
                order by version desc limit 1""", type, name, version)
                .stream().findFirst()
                .orElseThrow(() -> notFound("no such definition or version"));
    }

    /** A saved process as the application reads it: steps, lines and every way through. */
    @GetMapping("/bpmn/{name}/flow")
    Map<String, Object> flow(@PathVariable String name, @RequestParam(required = false) Integer version) {
        Map<String, Object> saved = get("bpmn", name, version);
        Map<String, Object> answer = new LinkedHashMap<>(saved);
        answer.remove("content");
        try {
            answer.put("flow", ProcessReader.flow(name, (String) saved.get("content")));
        } catch (ProcessReader.Refused refused) {
            // Saved by an application that accepted more than this one does.
            answer.put("problem", refused.getMessage());
        }
        return answer;
    }

    @GetMapping("/{type}/{name}/versions")
    List<Map<String, Object>> versions(@PathVariable String type, @PathVariable String name) {
        List<Map<String, Object>> versions = jdbc.queryForList("""
                select version, note, created_at::text as created_at from adm_definition
                where type = ? and type = 'bpmn' and name = ? order by version""", type, name);
        if (versions.isEmpty()) {
            throw notFound("no such definition");
        }
        return versions;
    }
}
