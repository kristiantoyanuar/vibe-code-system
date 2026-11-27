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

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;


public class Tx {
    static Runnable posting = () -> { };

    static BpmnProcess load(String file, javax.sql.DataSource db) throws Exception {
        long t = System.nanoTime();
        SemanticModules modules = new SemanticModules();
        modules.addSemanticModule(new BPMNSemanticModule());
        modules.addSemanticModule(new BPMNExtensionsSemanticModule());
        modules.addSemanticModule(new BPMNDISemanticModule());
        Process definition = new XmlProcessReader(modules, Tx.class.getClassLoader())
                .read(new StringReader(Files.readString(Path.of(file)))).get(0);
        compileConditions((org.jbpm.workflow.core.WorkflowProcess) definition);
        DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
        handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
        handlers.register("PostJournal", new DefaultKogitoWorkItemHandler() {
            @Override
            public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager m, KogitoWorkItemHandler h, KogitoWorkItem item, WorkItemTransition tr) {
                posting.run();
                return Optional.of(h.completeTransition(item.getPhaseStatus(), Map.of()));
            }
        });
        StaticProcessConfig config = new StaticProcessConfig(handlers,
                new DefaultProcessEventListenerConfig(), new DefaultUnitOfWorkManager(new CollectingUnitOfWorkFactory()));
        org.kie.kogito.Application app = new org.kie.kogito.StaticApplication(
                new org.kie.kogito.StaticConfig(org.kie.kogito.Addons.EMTPY, config));
        BpmnProcess process = new BpmnProcess(definition, config, app);
        process.setProcessInstancesFactory(new ProcessInstancesFactory() {
            @SuppressWarnings("unchecked")
            public MutableProcessInstances createProcessInstances(org.kie.kogito.process.Process<?> p) {
                return new JDBCProcessInstances(p, db, true);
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
        System.out.println("  compiled " + n + " conditions");
    }


    static JdbcTemplate sql;
    static TransactionTemplate tx;
    static BpmnProcess p;
    static String id;

    static String state() {
        var j = sql.queryForMap("select status, posted_count, xmin::text x from journal where id = ?", id);
        var rows = sql.queryForList("select version, xmin::text x from process_instances where id = ?", id);
        String proc = tx.execute(t -> p.instances().findById(id)
                .map(i -> i.status() == 1 ? "waiting at " + i.workItems().get(0).getParameters().get("TaskName") : "status " + i.status())
                .orElse("finished"));
        return "journal=" + j.get("status") + " posted " + j.get("posted_count") + "x, process=" + proc
                + "  [tx journal " + j.get("x") + ", process " + (rows.isEmpty() ? "row removed" : rows.get(0).get("x")) + "]";
    }

    static void newJournal() {
        id = tx.execute(t -> {
            var i = p.createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount", 100L, "limit", 500L))));
            i.start();
            sql.update("insert into journal(id, status) values (?, 'awaiting')", i.id());
            return i.id();
        });
    }

    static void post() {
        sql.update("update journal set status = 'posted', posted_count = posted_count + 1 where id = ?", id);
    }

    /** One approval in one transaction. checkError: roll back if the engine kept an error instead of throwing. */
    static void approve(boolean checkError, Runnable afterwards) {
        tx.executeWithoutResult(t -> {
            var i = p.instances().findById(id).orElseThrow();
            i.completeWorkItem(i.workItems().get(0).getId(), Map.of("decision", "approved"));
            if (checkError && i.error().isPresent()) throw new IllegalStateException("engine error: " + i.error().get().errorMessage());
            afterwards.run();
        });
    }


    /** Two simultaneous approvals of the first step. Returns what ended up stored. */
    static String race(long amount, boolean lockJournal) throws Exception {
        id = tx.execute(t -> {
            var i = p.createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount", amount, "limit", 500L))));
            i.start();
            sql.update("insert into journal(id, status) values (?, 'awaiting')", i.id());
            return i.id();
        });
        String step = tx.execute(t -> p.instances().findById(id).orElseThrow().workItems().get(0).getId());
        var gate = new java.util.concurrent.CountDownLatch(1);
        var ok = new java.util.concurrent.atomic.AtomicInteger();
        var why = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        Runnable one = () -> {
            try {
                gate.await();
                tx.executeWithoutResult(t -> {
                    if (lockJournal) sql.queryForList("select 1 from journal where id = ? for update", id);
                    var i = p.instances().findById(id).orElseThrow(() -> new IllegalStateException("already finished"));
                    if (!i.workItems().get(0).getId().equals(step)) throw new IllegalStateException("step already done");
                    if (!lockJournal) try { Thread.sleep(300); } catch (InterruptedException e) { }
                    i.completeWorkItem(step, Map.of("decision", "approved"));
                    if (i.error().isPresent()) throw new IllegalStateException("engine error");
                });
                ok.incrementAndGet();
            } catch (Throwable e) {
                why.add(e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).split("\n")[0]);
            }
        };
        var a = new Thread(one);
        var b = new Thread(one);
        a.start(); b.start(); gate.countDown(); a.join(); b.join();
        return "succeeded " + ok.get() + ", refused " + why + " | " + state();
    }

    static void attempt(String name, Runnable action) {
        System.out.println("--- " + name);
        try {
            action.run();
            System.out.println("  call returned normally");
        } catch (Throwable e) {
            System.out.println("  call failed: " + e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage()).split("\n")[0]);
        }
        System.out.println("  " + state());
    }

    public static void main(String[] args) throws Exception {
        PGSimpleDataSource raw = new PGSimpleDataSource();
        raw.setURL("jdbc:postgresql://se-exp-db:5432/postgres");
        raw.setUser("postgres");
        raw.setPassword("x");
        var db = new TransactionAwareDataSourceProxy(raw);
        sql = new JdbcTemplate(db);
        tx = new TransactionTemplate(new DataSourceTransactionManager(raw));
        p = load("bpmn/v1-mvel.bpmn", db);

        if (args.length > 0 && args[0].equals("race")) {
            posting = Tx::post;
            for (boolean locked : new boolean[] {false, true}) {
                for (long amount : new long[] {100, 900}) {
                    Map<String, Integer> seen = new TreeMap<>();
                    String example = "";
                    for (int n = 0; n < 20; n++) {
                        String r = race(amount, locked);
                        String key = r.substring(0, r.indexOf(',')) + " / posted " + r.replaceAll(".*posted (\\d+)x.*", "$1") + "x";
                        seen.merge(key, 1, Integer::sum);
                        example = r;
                    }
                    System.out.println((locked ? "WITH row lock" : "no row lock") + ", amount " + amount
                            + (amount > 500 ? " (waits for second approval)" : " (posts)") + ": " + seen);
                    System.out.println("    e.g. " + example);
                }
            }
            return;
        }
        if (args.length > 0 && args[0].equals("kill")) {
            newJournal();
            System.out.println("ID " + id);
            posting = () -> { post(); System.out.println("  posting written, killing the process now"); System.out.flush(); Runtime.getRuntime().halt(9); };
            approve(true, () -> { });
            return;
        }
        if (args.length > 0) {
            id = args[1];
            System.out.println("  " + state());
            return;
        }

        posting = Tx::post;
        newJournal();
        System.out.println("start: " + state());
        attempt("1. normal approval", () -> approve(true, () -> { }));

        newJournal();
        attempt("2. something fails after the engine finished, before commit",
                () -> approve(true, () -> { throw new IllegalStateException("later step failed"); }));

        newJournal();
        posting = () -> { post(); throw new IllegalStateException("posting failed halfway"); };
        attempt("3. posting step fails, caller does NOT check the engine error", () -> approve(false, () -> { }));

        newJournal();
        attempt("4. posting step fails, caller checks the engine error", () -> approve(true, () -> { }));
        posting = Tx::post;
        attempt("4b. approve again after the fault is gone", () -> approve(true, () -> { }));

        newJournal();
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var results = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        Runnable one = () -> {
            try {
                tx.executeWithoutResult(t -> {
                    var i = p.instances().findById(id).orElseThrow();
                    var item = i.workItems().get(0).getId();
                    try { barrier.await(); } catch (Exception e) { throw new RuntimeException(e); }
                    i.completeWorkItem(item, Map.of("decision", "approved"));
                    if (i.error().isPresent()) throw new IllegalStateException("engine error: " + i.error().get().errorMessage());
                });
                results.add("succeeded");
            } catch (Throwable e) {
                results.add("failed (" + e.getClass().getSimpleName() + ")");
            }
        };
        attempt("5. two people approve the same journal at the same moment", () -> {
            var a = new Thread(one);
            var b = new Thread(one);
            a.start();
            b.start();
            try { a.join(); b.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
            System.out.println("  " + results);
        });
    }
}
