import java.io.StringReader;
import java.nio.file.*;
import java.util.*;
import org.jbpm.bpmn2.xml.*;
import org.jbpm.compiler.xml.XmlProcessReader;
import org.jbpm.compiler.xml.core.SemanticModules;
import org.kie.api.definition.process.Process;
import org.kie.kogito.internal.process.workitem.*;
import org.kie.kogito.persistence.jdbc.JDBCProcessInstances;
import org.kie.kogito.process.*;
import org.kie.kogito.process.bpmn2.*;
import org.kie.kogito.process.impl.*;
import org.kie.kogito.process.workitems.impl.DefaultKogitoWorkItemHandler;
import org.kie.kogito.services.uow.*;
import org.postgresql.ds.PGSimpleDataSource;

/** Commands: start <file> <amount> | complete <file> <instance> <approved|rejected> | list <file> */
public class Exp {
    static BpmnProcess load(String file) throws Exception {
        long t = System.nanoTime();
        SemanticModules modules = new SemanticModules();
        modules.addSemanticModule(new BPMNSemanticModule());
        modules.addSemanticModule(new BPMNExtensionsSemanticModule());
        modules.addSemanticModule(new BPMNDISemanticModule());
        Process definition = new XmlProcessReader(modules, Exp.class.getClassLoader())
                .read(new StringReader(Files.readString(Path.of(file)))).get(0);
        compileConditions((org.jbpm.workflow.core.WorkflowProcess) definition);
        DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
        handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
        handlers.register("PostJournal", new DefaultKogitoWorkItemHandler() {
            @Override
            public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager m, KogitoWorkItemHandler h, KogitoWorkItem item, WorkItemTransition tr) {
                System.out.println("  >> application code ran: PostJournal amount=" + item.getParameter("amount"));
                return Optional.of(h.completeTransition(item.getPhaseStatus(), Map.of()));
            }
        });
        StaticProcessConfig config = new StaticProcessConfig(handlers,
                new DefaultProcessEventListenerConfig(), new DefaultUnitOfWorkManager(new CollectingUnitOfWorkFactory()));
        org.kie.kogito.Application app = new org.kie.kogito.StaticApplication(
                new org.kie.kogito.StaticConfig(org.kie.kogito.Addons.EMTPY, config));
        BpmnProcess process = new BpmnProcess(definition, config, app);
        PGSimpleDataSource db = new PGSimpleDataSource();
        db.setURL("jdbc:postgresql://se-exp-db:5432/postgres");
        db.setUser("postgres");
        db.setPassword("x");
        process.setProcessInstancesFactory(new ProcessInstancesFactory() {
            @SuppressWarnings("unchecked")
            public MutableProcessInstances createProcessInstances(org.kie.kogito.process.Process<?> p) {
                return new JDBCProcessInstances(p, db, false);
            }
        });
        process.activate();
        System.out.println("  loaded " + process.id() + " version " + process.version() + " in " + (System.nanoTime() - t) / 1_000_000 + " ms");
        return process;
    }

    /** What the build step normally does: make each gateway condition executable. Here with MVEL. */
    static void compileConditions(org.jbpm.workflow.core.WorkflowProcess definition) {
        int n = 0;
        for (var node : definition.getNodes()) {
            if (!(node instanceof org.jbpm.workflow.core.node.Split split)) continue;
            for (var connections : node.getOutgoingConnections().values()) {
                for (var connection : connections) {
                    var constraints = split.getConstraints(connection);
                    if (constraints == null || constraints.isEmpty()) continue;
                    var old = constraints.iterator().next();
                    var compiled = org.mvel2.MVEL.compileExpression(old.getConstraint());
                    var evaluator = new org.jbpm.process.instance.impl.ReturnValueConstraintEvaluator();
                    evaluator.setConstraint(old.getConstraint());
                    evaluator.setName(old.getName());
                    evaluator.setType(old.getType());
                    evaluator.setDialect(old.getDialect());
                    evaluator.setPriority(old.getPriority());
                    evaluator.setEvaluator(context -> {
                        Map<String, Object> variables = new HashMap<>();
                        for (String name : List.of("amount", "limit", "decision")) variables.put(name, context.getVariable(name));
                        return org.mvel2.MVEL.executeExpression(compiled, variables);
                    });
                    split.removeConstraint(connection);
                    split.setConstraint(connection, evaluator);
                    n++;
                }
            }
        }
        System.out.println("  compiled " + n + " conditions");
    }

    static void show(ProcessInstance<BpmnVariables> i) {
        String waiting = i.status() == ProcessInstance.STATE_ACTIVE
                ? i.workItems().stream().map(w -> String.valueOf(w.getParameters().get("TaskName"))).toList().toString() : "-";
        System.out.println("  " + i.id() + " v" + i.process().version() + " status=" + i.status() + " waiting=" + waiting + " vars=" + i.variables().toMap());
    }

    public static void main(String[] args) throws Exception {
        BpmnProcess p = load(args[1]);
        switch (args[0]) {
            case "start" -> {
                ProcessInstance<BpmnVariables> i = p.createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount", Long.parseLong(args[2]), "limit", 500L))));
                i.start();
                if (i.error().isPresent()) System.out.println("  ERROR " + i.error().get().errorMessage());
                show(i);
                System.out.println("ID " + i.id());
            }
            case "complete" -> {
                ProcessInstance<BpmnVariables> i = p.instances().findById(args[2]).orElse(null);
                if (i == null) { System.out.println("  not found by this definition"); return; }
                i.completeWorkItem(i.workItems().get(0).getId(), Map.of("decision", args[3]));
                if (i.error().isPresent()) System.out.println("  ERROR " + i.error().get().errorMessage());
                show(i);
            }
            case "retry" -> {
                ProcessInstance<BpmnVariables> i = p.instances().findById(args[2]).orElseThrow();
                i.error().orElseThrow().retrigger();
                if (i.error().isPresent()) System.out.println("  ERROR " + i.error().get().errorMessage());
                show(i);
            }
            case "list" -> p.instances().stream().forEach(Exp::show);
        }
    }
}
