package dev.superengineer.api;

/**
 * One action a process may call. A service offers it as a bean named after the action, such as "PostJournal".
 * It runs inside the transaction of whoever moved the process on, so throwing undoes everything.
 */
public interface Action {

    void run(String runId);
}
