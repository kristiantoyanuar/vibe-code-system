package dev.superengineer.platform;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.kie.kogito.Addons;
import org.kie.kogito.StaticApplication;
import org.kie.kogito.StaticConfig;
import org.kie.kogito.internal.process.workitem.KogitoWorkItem;
import org.kie.kogito.internal.process.workitem.KogitoWorkItemHandler;
import org.kie.kogito.internal.process.workitem.KogitoWorkItemManager;
import org.kie.kogito.internal.process.workitem.WorkItemTransition;
import org.kie.kogito.persistence.jdbc.JDBCProcessInstances;
import org.kie.kogito.process.MutableProcessInstances;
import org.kie.kogito.process.ProcessInstancesFactory;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.kie.kogito.process.impl.DefaultProcessEventListenerConfig;
import org.kie.kogito.process.impl.DefaultWorkItemHandlerConfig;
import org.kie.kogito.process.impl.StaticProcessConfig;
import org.kie.kogito.process.workitems.impl.DefaultKogitoWorkItemHandler;
import org.kie.kogito.services.uow.CollectingUnitOfWorkFactory;
import org.kie.kogito.services.uow.DefaultUnitOfWorkManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The saved processes that are ready to run, by name and version.
 *
 * <p>A run stays on the version it started with, so versions sit side by side. A save adds its version once it is
 * committed. At startup the newest version of each process is loaded, and every older one that still has runs.
 */
@Component
class ProcessRegistry implements SmartInitializingSingleton {

    /** What health shows: the loaded versions of each process, and those that could not be loaded. */
    record Status(Map<String, TreeSet<Integer>> loaded, List<Broken> broken) {}

    record Broken(String process, int version, String reason) {}

    private record Key(String name, int version) {}

    private static final Logger LOG = LoggerFactory.getLogger(ProcessRegistry.class);

    private final Map<Key, BpmnProcess> loaded = new ConcurrentHashMap<>();
    private final Map<Key, String> broken = new ConcurrentHashMap<>();
    // The newest saved version, loaded or not, so that a broken one is never silently replaced by an older one.
    private final Map<String, Integer> newest = new ConcurrentHashMap<>();

    private final JdbcTemplate jdbc;
    private final DataSource inTransaction;
    private final Map<String, ProcessAction> actions;

    private final ServiceHost services;

    ProcessRegistry(JdbcTemplate jdbc, DataSource dataSource, ObjectProvider<ProcessAction> actions,
            ServiceHost services) {
        this.services = services;
        this.jdbc = jdbc;
        // So the engine writes on the connection of the surrounding transaction, and commits or rolls back with it.
        this.inTransaction = new TransactionAwareDataSourceProxy(dataSource);
        this.actions = actions.stream().collect(Collectors.toMap(ProcessAction::name, Function.identity()));
    }

    /** After the database migrations and before the first request. */
    @Override
    public void afterSingletonsInstantiated() {
        load();
    }

    /**
     * Forgets everything and loads again from the database, as at start. For an import, which swaps the database
     * under the running application (docs/box-migration.md): runs while no request is being served.
     */
    void reloadAll() {
        loaded.clear();
        broken.clear();
        newest.clear();
        load();
    }

    private void load() {
        jdbc.query("""
                select d.name, d.version, d.content from adm_definition d
                where d.type = 'bpmn' and (
                    d.version = (select max(version) from adm_definition where type = 'bpmn' and name = d.name)
                    or exists (select 1 from process_instances p
                               where p.process_id = d.name and p.process_version = d.version::text))
                order by d.name, d.version""", row -> {
            String name = row.getString("name");
            int version = row.getInt("version");
            try {
                add(name, version, build(name, version, row.getString("content")));
            } catch (RuntimeException | LinkageError e) {
                // One bad version must not stop the application.
                LOG.error("Process {} version {} could not be loaded", name, version, e);
                broken.put(new Key(name, version), String.valueOf(e.getMessage()));
                newest.merge(name, version, Math::max);
            }
        });
        LOG.info("Processes loaded: {}", status().loaded());
    }

    /**
     * Checks the text and makes it ready to run, without offering it to anyone yet.
     *
     * @throws ProcessReader.Refused with the reason, if it cannot be used
     */
    BpmnProcess build(String name, int version, String bpmn) {
        var definition = ProcessReader.read(name, version, bpmn);
        try {
            DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
            // A waiting step: nothing happens until someone completes it.
            handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
            ProcessContract.ALL.get(name).actions().forEach(action -> handlers.register(action, handler(action)));
            StaticProcessConfig config = new StaticProcessConfig(handlers, new DefaultProcessEventListenerConfig(),
                    new DefaultUnitOfWorkManager(new CollectingUnitOfWorkFactory()));
            BpmnProcess process = new BpmnProcess(definition, config,
                    new StaticApplication(new StaticConfig(Addons.EMTPY, config)));
            process.setProcessInstancesFactory(new ProcessInstancesFactory() {
                @Override
                @SuppressWarnings("unchecked")
                public MutableProcessInstances createProcessInstances(org.kie.kogito.process.Process<?> p) {
                    return new JDBCProcessInstances(p, inTransaction, true);
                }
            });
            process.activate();
            return process;
        } catch (RuntimeException e) {
            throw new ProcessReader.Refused("jBPM cannot load it: " + e.getMessage());
        }
    }

    /** Offers a built version. Call only once its text is committed. */
    void add(String name, int version, BpmnProcess process) {
        loaded.put(new Key(name, version), process);
        broken.remove(new Key(name, version));
        newest.merge(name, version, Math::max);
    }

    /** The version a new run starts on. */
    BpmnProcess newest(String name) {
        Integer version = newest.get(name);
        if (version == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "no process called '" + name + "' has been saved");
        }
        return get(name, version);
    }

    /** The version an existing run is on. */
    BpmnProcess get(String name, int version) {
        BpmnProcess process = loaded.get(new Key(name, version));
        if (process == null) {
            String reason = broken.getOrDefault(new Key(name, version), "it is not loaded");
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "process '" + name + "' version " + version + " cannot be used: " + reason);
        }
        return process;
    }

    Status status() {
        Map<String, TreeSet<Integer>> versions = new TreeMap<>();
        loaded.keySet().forEach(key -> versions.computeIfAbsent(key.name(), name -> new TreeSet<>()).add(key.version()));
        List<Broken> failed = broken.entrySet().stream()
                .map(entry -> new Broken(entry.getKey().name(), entry.getKey().version(), entry.getValue()))
                .sorted((a, b) -> a.process().equals(b.process())
                        ? Integer.compare(a.version(), b.version()) : a.process().compareTo(b.process()))
                .toList();
        return new Status(versions, failed);
    }

    private KogitoWorkItemHandler handler(String name) {
        return new DefaultKogitoWorkItemHandler() {
            @Override
            public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager manager,
                    KogitoWorkItemHandler handler, KogitoWorkItem item, WorkItemTransition transition) {
                // Built into the application, or else offered by a deployed service.
                ProcessAction action = actions.get(name);
                if (action != null) {
                    action.run(item);
                } else if (!services.run(name, item.getProcessInstanceStringId())) {
                    throw new IllegalStateException("the application has no code yet for the action " + name);
                }
                return Optional.of(handler.completeTransition(item.getPhaseStatus(), Map.of()));
            }
        };
    }
}
