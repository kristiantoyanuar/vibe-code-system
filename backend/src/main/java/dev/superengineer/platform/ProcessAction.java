package dev.superengineer.platform;

import org.kie.kogito.internal.process.workitem.KogitoWorkItem;

/**
 * One action a process may call, by the name in {@link ProcessContract#actions()}. It runs inside the caller's
 * transaction. The engine catches what it throws, so the caller must check the instance for an error.
 */
interface ProcessAction {

    String name();

    void run(KogitoWorkItem item);
}
