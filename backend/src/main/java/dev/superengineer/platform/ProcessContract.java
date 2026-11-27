package dev.superengineer.platform;

import dev.superengineer.platform.Condition.Type;
import java.util.Map;
import java.util.Set;

/**
 * What the application's Java code can do for one process. A saved process may arrange these, not invent others.
 *
 * @param values      values a condition may use
 * @param stepResults the values a person's action on a waiting step supplies
 * @param steps       waiting steps the application knows who may act on
 * @param actions     Java actions a process may call
 * @param finishing   actions that settle the matter: every path must pass one before it ends
 */
record ProcessContract(Map<String, Type> values, Set<String> stepResults, Set<String> steps, Set<String> actions,
        Set<String> finishing) {

    /** By process name. */
    static final Map<String, ProcessContract> ALL = Map.of(
            "journal-approval", new ProcessContract(
                    Map.of("amount", Type.NUMBER, "decision", Type.TEXT, "secondNeeded", Type.BOOLEAN),
                    Set.of("decision", "secondNeeded"),
                    Set.of("first-approval", "second-approval"),
                    Set.of("PostJournal", "ReturnToDraft"),
                    Set.of("PostJournal", "ReturnToDraft")));
}
