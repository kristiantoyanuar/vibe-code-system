package dev.superengineer.platform;

import java.util.*;
import org.kie.kogito.process.bpmn2.BpmnVariables;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** EXPERIMENT ONLY. */
@RestController
@RequestMapping("/api/exp")
class ExpController {
    private final ExpProcesses processes;
    private final JdbcTemplate jdbc;

    ExpController(ExpProcesses processes, JdbcTemplate jdbc) {
        this.processes = processes;
        this.jdbc = jdbc;
    }

    @PostMapping("/load/{name}/{version}")
    String load(@PathVariable String name, @PathVariable int version) {
        processes.load(name, version);
        return "loaded; in memory " + new TreeSet<>(processes.loaded.keySet());
    }

    @PostMapping("/journals")
    @Transactional
    String start(@RequestParam String process, @RequestParam long amount) {
        int version = processes.loaded.keySet().stream().filter(k -> k.startsWith(process + ":"))
                .mapToInt(k -> Integer.parseInt(k.substring(k.indexOf(':') + 1))).max().orElseThrow();
        Integer id = jdbc.queryForObject("insert into exp_journal (process, version, status) values (?, ?, 'awaiting') returning id",
                Integer.class, process, version);
        var instance = processes.loaded.get(process + ":" + version)
                .createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount", amount, "limit", 500L))));
        instance.start();
        jdbc.update("update exp_journal set instance_id = ? where id = ?", instance.id(), id);
        return "journal " + id + " on version " + version;
    }

    /** One transaction: lock the journal, check the step still waits, move the process, check the engine. */
    @PostMapping("/journals/{id}/approve")
    @Transactional
    String approve(@PathVariable int id, @RequestParam String step, @RequestParam(defaultValue = "") String fail,
            @RequestParam(defaultValue = "0") long holdMs) throws InterruptedException {
        var journal = jdbc.queryForMap("select * from exp_journal where id = ? for update", id);
        Thread.sleep(holdMs);
        var instance = processes.loaded.get(journal.get("process") + ":" + journal.get("version"))
                .instances().findById((String) journal.get("instance_id")).orElse(null);
        if (instance == null || !step.equals(instance.workItems().get(0).getParameters().get("TaskName"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "step '" + step + "' is no longer waiting");
        }
        processes.failPosting = fail.equals("posting");
        try {
            instance.completeWorkItem(instance.workItems().get(0).getId(), Map.of("decision", "approved"));
        } finally {
            processes.failPosting = false;
        }
        if (instance.error().isPresent()) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "engine error: " + instance.error().get().errorMessage());
        }
        if (fail.equals("after")) {
            throw new IllegalStateException("a later step failed");
        }
        return "approved";
    }

    @GetMapping("/journals")
    String journals() {
        StringBuilder out = new StringBuilder();
        for (var j : jdbc.queryForList("select *, xmin::text as tx from exp_journal order by id")) {
            var rows = jdbc.queryForList("select xmin::text as tx from process_instances where id = ?", j.get("instance_id"));
            String waiting = processes.loaded.get(j.get("process") + ":" + j.get("version")).instances()
                    .findById((String) j.get("instance_id"))
                    .map(i -> "waiting " + i.workItems().get(0).getParameters().get("TaskName")).orElse("finished");
            out.append("J").append(j.get("id")).append(" v").append(j.get("version")).append(": ").append(j.get("status"))
                    .append(", posted ").append(j.get("posted_count")).append("x, process ").append(waiting)
                    .append("  [tx ").append(j.get("tx")).append("/").append(rows.isEmpty() ? "-" : rows.get(0).get("tx")).append("]\n");
        }
        return out.toString();
    }
}
