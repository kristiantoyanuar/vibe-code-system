package dev.superengineer.platform;

import dev.superengineer.api.Processes;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.kie.kogito.process.ProcessInstance;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.kie.kogito.process.bpmn2.BpmnVariables;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

/** Process runs for service code. The engine swallows errors from actions, so every call checks for one. */
@Component
class RunningProcesses implements Processes {

    private final ProcessRegistry registry;
    private final JdbcTemplate jdbc;

    RunningProcesses(ProcessRegistry registry, JdbcTemplate jdbc) {
        this.registry = registry;
        this.jdbc = jdbc;
    }

    @Override
    public String start(String process, Map<String, Object> values) {
        requireTransaction();
        var instance = registry.newest(process).createInstance(BpmnVariables.create(new HashMap<>(values)));
        instance.start();
        check(instance);
        return instance.id();
    }

    @Override
    public Optional<String> waitingAt(String process, String runId) {
        requireTransaction();
        return versionOf(process, runId)
                .flatMap(version -> version.instances().findById(runId))
                .flatMap(RunningProcesses::step);
    }

    @Override
    public Optional<String> complete(String process, String runId, String step, Map<String, Object> answer) {
        requireTransaction();
        var instance = versionOf(process, runId).flatMap(version -> version.instances().findById(runId))
                .orElseThrow(() -> conflict("this run of '" + process + "' has ended or does not exist"));
        String waiting = step(instance).orElse(null);
        if (!step.equals(waiting)) {
            throw conflict("the run waits at " + waiting + ", not at " + step);
        }
        instance.completeWorkItem(instance.workItems().getFirst().getId(), new HashMap<>(answer));
        check(instance);
        return instance.status() == ProcessInstance.STATE_ACTIVE ? waitingAt(process, runId) : Optional.empty();
    }

    /** A run stays on the version it started with. */
    private Optional<BpmnProcess> versionOf(String process, String runId) {
        return jdbc.queryForList("select process_version from process_instances where process_id = ? and id = ?",
                        String.class, process, runId)
                .stream().findFirst()
                .map(version -> registry.get(process, Integer.parseInt(version)));
    }

    private static Optional<String> step(ProcessInstance<?> instance) {
        return instance.workItems().stream().findFirst()
                .map(item -> String.valueOf(item.getParameters().get("TaskName")));
    }

    private static void check(ProcessInstance<?> instance) {
        instance.error().ifPresent(error -> {
            throw new IllegalStateException(error.errorMessage());
        });
    }

    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("call processes inside a transaction (@Transactional)");
        }
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
