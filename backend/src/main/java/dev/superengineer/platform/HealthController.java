package dev.superengineer.platform;

import java.util.Map;
import org.kie.kogito.Application;
import org.kie.kogito.process.Processes;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {

    private final Application engine;
    private final ObjectProvider<Processes> processes;
    private final JdbcTemplate jdbc;
    private final ProcessRegistry saved;
    private final ServiceHost services;
    private final GitCopy git;
    private final BoxMaintenance maintenance;
    private final Browser browser;

    HealthController(Application engine, ObjectProvider<Processes> processes, JdbcTemplate jdbc, ProcessRegistry saved,
            ServiceHost services, GitCopy git, BoxMaintenance maintenance, Browser browser) {
        this.browser = browser;
        this.maintenance = maintenance;
        this.git = git;
        this.services = services;
        this.engine = engine;
        this.processes = processes;
        this.jdbc = jdbc;
        this.saved = saved;
    }

    @GetMapping("/api/health")
    Map<String, Object> health() {
        // Absent until at least one BPMN file is compiled in.
        Processes definitions = processes.getIfAvailable();
        ProcessRegistry.Status status = saved.status();
        return Map.of(
                "engine", engine == null ? "DOWN" : "UP",
                "processDefinitions", (definitions == null ? 0 : definitions.processIds().size()) + status.loaded().size(),
                "processes", status,
                "services", services.status(),
                "git", git.status(),
                // "off" where the browser add-on is not installed (docs/screens-design.md).
                "browser", browser.status(),
                // Not asked while an import swaps the database: the pool is suspended and the answer would wait.
                "database", maintenance.isOn() ? "being replaced"
                        : jdbc.queryForObject("select current_setting('server_version')", String.class),
                "java", Runtime.version().feature());
    }
}
