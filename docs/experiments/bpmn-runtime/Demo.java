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

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.*;


/** One program that stays running. Flowcharts are handed to it while it runs. */
public class Demo {
    static final TreeMap<Integer, BpmnProcess> loaded = new TreeMap<>();
    static final Map<String, Integer> journals = new LinkedHashMap<>();  // journal id -> version it started on
    static final List<String> said = new ArrayList<>();

    static BpmnProcess load(String text) throws Exception {
        long t = System.nanoTime();
        SemanticModules modules = new SemanticModules();
        modules.addSemanticModule(new BPMNSemanticModule());
        modules.addSemanticModule(new BPMNExtensionsSemanticModule());
        modules.addSemanticModule(new BPMNDISemanticModule());
        Process definition = new XmlProcessReader(modules, Demo.class.getClassLoader())
                .read(new StringReader(text)).get(0);
        compileConditions((org.jbpm.workflow.core.WorkflowProcess) definition);
        DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
        handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
        handlers.register("PostJournal", new DefaultKogitoWorkItemHandler() {
            @Override
            public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager m, KogitoWorkItemHandler h, KogitoWorkItem item, WorkItemTransition tr) {
                said.add("the Java action PostJournal ran for amount " + item.getParameter("amount"));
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
    }


    static String where(String id) {
        return loaded.get(journals.get(id)).instances().findById(id)
                .map(i -> "waiting at '" + i.workItems().get(0).getParameters().get("TaskName") + "' approval")
                .orElse("finished");
    }

    static String handle(String path, String query, String body) throws Exception {
        said.clear();
        Map<String, String> q = new HashMap<>();
        if (query != null) for (String pair : query.split("&")) q.put(pair.split("=")[0], pair.split("=")[1]);
        switch (path) {
            case "/process" -> {
                BpmnProcess p = load(body);
                loaded.put(Integer.parseInt(p.version()), p);
                said.add("read the flowchart and added version " + p.version() + "; versions in memory now " + loaded.keySet());
            }
            case "/journal" -> {
                var latest = loaded.lastEntry();
                var i = latest.getValue().createInstance(BpmnVariables.create(
                        new HashMap<>(Map.of("amount", Long.parseLong(q.get("amount")), "limit", 500L))));
                i.start();
                journals.put(i.id(), latest.getKey());
                String name = "J" + journals.size();
                said.add(name + " started on version " + latest.getKey() + ", " + where(i.id()));
            }
            case "/approve" -> {
                String name = q.get("journal");
                String id = new ArrayList<>(journals.keySet()).get(Integer.parseInt(name.substring(1)) - 1);
                var i = loaded.get(journals.get(id)).instances().findById(id).orElseThrow();
                i.completeWorkItem(i.workItems().get(0).getId(), Map.of("decision", "approved"));
                said.add(name + " (version " + journals.get(id) + ") approved, now " + where(id));
            }
        }
        return String.join("\n", said) + "\n";
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 9000), 0);
        server.createContext("/", exchange -> {
            String reply;
            try {
                reply = handle(exchange.getRequestURI().getPath(), exchange.getRequestURI().getQuery(),
                        new String(exchange.getRequestBody().readAllBytes()));
            } catch (Throwable e) {
                reply = "ERROR " + e + "\n";
            }
            byte[] bytes = reply.getBytes();
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        System.out.println("running");
    }
}
