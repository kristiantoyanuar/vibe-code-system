package dev.superengineer.api;

import java.util.Map;
import java.util.Optional;

/**
 * Saved processes, for service code. Call these inside a transaction ({@code @Transactional}). Lock your business row
 * ({@code select ... for update}) before {@link #complete}, otherwise two people can act on the same step.
 */
public interface Processes {

    /** Starts a run on the newest version. Numbers must be BigDecimal. Returns the run's id: keep it. */
    String start(String process, Map<String, Object> values);

    /** The waiting step, or empty if the run has ended. */
    Optional<String> waitingAt(String process, String runId);

    /** Completes the waiting step, refusing if it is not {@code step}. Returns the next waiting step, if any. */
    Optional<String> complete(String process, String runId, String step, Map<String, Object> answer);
}
