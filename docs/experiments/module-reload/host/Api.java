package dev.superengineer.platform;

import java.util.Map;

/** What a module sees of the platform. Experiment only. */
public final class Api {

    private Api() {
    }

    /** One process action, found in the module as a bean with the action's name. */
    public interface Action {
        void run(String runId);
    }

    /** The engine, for module code. */
    public interface Processes {
        String start(Map<String, Object> variables);

        /** Completes the waiting step and fails if the engine reports an error. */
        void complete(String runId, Map<String, Object> answer);
    }
}
