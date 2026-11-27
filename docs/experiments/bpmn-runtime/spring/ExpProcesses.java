package dev.superengineer.platform;

import java.io.StringReader;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;
import org.jbpm.bpmn2.xml.*;
import org.jbpm.compiler.xml.XmlProcessReader;
import org.jbpm.compiler.xml.core.SemanticModules;
import org.jbpm.process.instance.impl.ReturnValueConstraintEvaluator;
import org.jbpm.workflow.core.node.Split;
import org.kie.kogito.internal.process.workitem.*;
import org.kie.kogito.persistence.jdbc.JDBCProcessInstances;
import org.kie.kogito.process.*;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.kie.kogito.process.impl.*;
import org.kie.kogito.process.workitems.impl.DefaultKogitoWorkItemHandler;
import org.kie.kogito.services.uow.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.stereotype.Component;

/** EXPERIMENT ONLY. Loads BPMN saved in adm_definition while the application runs. */
@Component
class ExpProcesses implements ApplicationRunner {
    final Map<String, BpmnProcess> loaded = new ConcurrentHashMap<>();   // "name:version"
    volatile boolean failPosting;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    ExpProcesses(JdbcTemplate jdbc, DataSource dataSource) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    /** At startup: the table for test journals, then every saved version again. */
    @Override
    public void run(ApplicationArguments args) {
        jdbc.execute("create table if not exists exp_journal (id serial primary key, process text not null, "
                + "version int not null, instance_id text, status text not null, posted_count int not null default 0)");
        jdbc.queryForList("select name, version from adm_definition where type = 'bpmn' order by name, version")
                .forEach(row -> load((String) row.get("name"), (Integer) row.get("version")));
        System.out.println("EXP loaded at startup: " + new TreeSet<>(loaded.keySet()));
    }

    void load(String name, int version) {
        String text = jdbc.queryForObject("select content from adm_definition where type = 'bpmn' and name = ? and version = ?",
                String.class, name, version);
        try {
            SemanticModules modules = new SemanticModules();
            modules.addSemanticModule(new BPMNSemanticModule());
            modules.addSemanticModule(new BPMNExtensionsSemanticModule());
            modules.addSemanticModule(new BPMNDISemanticModule());
            var definition = new XmlProcessReader(modules, Thread.currentThread().getContextClassLoader())
                    .read(new StringReader(text)).get(0);
            // The platform's number, whatever the file says.
            ((org.jbpm.process.core.Process) definition).setVersion(String.valueOf(version));
            conditions((org.jbpm.workflow.core.WorkflowProcess) definition);

            DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
            handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
            handlers.register("PostJournal", new DefaultKogitoWorkItemHandler() {
                @Override
                public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager m, KogitoWorkItemHandler h,
                        KogitoWorkItem item, WorkItemTransition transition) {
                    jdbc.update("update exp_journal set status = 'posted', posted_count = posted_count + 1 where instance_id = ?",
                            item.getProcessInstanceStringId());
                    if (failPosting) throw new IllegalStateException("posting failed halfway");
                    return Optional.of(h.completeTransition(item.getPhaseStatus(), Map.of()));
                }
            });
            StaticProcessConfig config = new StaticProcessConfig(handlers, new DefaultProcessEventListenerConfig(),
                    new DefaultUnitOfWorkManager(new CollectingUnitOfWorkFactory()));
            BpmnProcess process = new BpmnProcess(definition, config,
                    new org.kie.kogito.StaticApplication(new org.kie.kogito.StaticConfig(org.kie.kogito.Addons.EMTPY, config)));
            // The proxy makes the engine use the same connection as the surrounding Spring transaction.
            DataSource inTransaction = new TransactionAwareDataSourceProxy(dataSource);
            process.setProcessInstancesFactory(new ProcessInstancesFactory() {
                @SuppressWarnings("unchecked")
                public MutableProcessInstances createProcessInstances(org.kie.kogito.process.Process<?> p) {
                    return new JDBCProcessInstances(p, inTransaction, true);
                }
            });
            process.activate();
            loaded.put(name + ":" + version, process);
        } catch (Exception e) {
            throw new IllegalStateException("cannot load " + name + " " + version + ": " + e.getMessage(), e);
        }
    }

    /** MVEL for the experiment only. It can run Java, so it is not for real use. */
    private void conditions(org.jbpm.workflow.core.WorkflowProcess definition) {
        for (var node : definition.getNodes()) {
            if (!(node instanceof Split split)) continue;
            for (var connections : node.getOutgoingConnections().values()) {
                for (var connection : connections) {
                    var constraints = split.getConstraints(connection);
                    if (constraints == null || constraints.isEmpty()) continue;
                    var old = constraints.iterator().next();
                    var compiled = org.mvel2.MVEL.compileExpression(old.getConstraint());
                    var evaluator = new ReturnValueConstraintEvaluator();
                    evaluator.setConstraint(old.getConstraint());
                    evaluator.setName(old.getName());
                    evaluator.setType(old.getType());
                    evaluator.setDialect(old.getDialect());
                    evaluator.setPriority(old.getPriority());
                    evaluator.setEvaluator(context -> {
                        Map<String, Object> variables = new HashMap<>();
                        for (String v : List.of("amount", "limit", "decision")) variables.put(v, context.getVariable(v));
                        return org.mvel2.MVEL.executeExpression(compiled, variables);
                    });
                    split.removeConstraint(connection);
                    split.setConstraint(connection, evaluator);
                }
            }
        }
    }
}
