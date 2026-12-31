package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The remote server's jobs, for the MCP server (docs/ssh-tools-design.md). On the main port only, which nginx does
 * not expose: the admin port answers 404.
 */
@RestController
@RequestMapping("/api/ssh")
class SshController {

    record Run(String command, String cwd, Integer waitSeconds, Integer maxSeconds, String startedBy) {}

    record Start(String command, String cwd, String label, Integer maxSeconds, String startedBy) {}

    record Stop(Boolean force) {}

    private final SshJobs jobs;
    private final int adminPort;

    SshController(SshJobs jobs, @Value("${admin.port:8082}") int adminPort) {
        this.jobs = jobs;
        this.adminPort = adminPort;
    }

    @ModelAttribute
    void mainPortOnly(HttpServletRequest request) {
        if (request.getLocalPort() == adminPort) {
            throw notFound("no such path");
        }
    }

    /** Starts, waits, and answers the job with the end of its output. A command still running is left to run. */
    @PostMapping(path = "/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> run(@RequestBody Run run) {
        int wait = SshJobs.between(run.waitSeconds(), 30, 0, SshJobs.MOST_WAIT, "wait_seconds");
        String id = jobs.start(run.command(), run.cwd(), null, run.maxSeconds(), run.startedBy());
        try {
            return jobs.output(id, null, null, wait);
        } catch (ResponseStatusException e) {
            // The command runs: the caller must learn its id, or it may be run a second time.
            throw new ResponseStatusException(e.getStatusCode(), e.getReason() + ". The command was started as job "
                    + id + ": follow it with ssh_job_output instead of running it again");
        }
    }

    @PostMapping(path = "/jobs", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> start(@RequestBody Start start) {
        String id = jobs.start(start.command(), start.cwd(), start.label(), start.maxSeconds(), start.startedBy());
        // As recorded: asking the server again could fail and lose the id.
        return jobs.record(id);
    }

    @GetMapping("/jobs")
    Map<String, Object> list(@RequestParam(required = false) String state,
            @RequestParam(required = false) Integer limit) {
        return jobs.list(state, limit);
    }

    @GetMapping("/jobs/{id}")
    Map<String, Object> get(@PathVariable String id) {
        return jobs.get(id);
    }

    @GetMapping("/jobs/{id}/output")
    Map<String, Object> output(@PathVariable String id, @RequestParam(required = false) Long offset,
            @RequestParam(required = false) Integer tailLines,
            @RequestParam(required = false) Integer waitSeconds) {
        return jobs.output(id, offset, tailLines, waitSeconds);
    }

    @PostMapping(path = "/jobs/{id}/stop", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> stop(@PathVariable String id, @RequestBody Stop stop) {
        return jobs.stop(id, Boolean.TRUE.equals(stop.force()));
    }
}
