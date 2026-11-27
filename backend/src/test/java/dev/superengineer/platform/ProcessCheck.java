package dev.superengineer.platform;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.kie.kogito.internal.process.workitem.KogitoWorkItem;
import org.kie.kogito.internal.process.workitem.KogitoWorkItemHandler;
import org.kie.kogito.internal.process.workitem.KogitoWorkItemManager;
import org.kie.kogito.internal.process.workitem.WorkItemTransition;
import org.kie.kogito.process.ProcessInstance;
import org.kie.kogito.process.bpmn2.BpmnProcess;
import org.kie.kogito.process.bpmn2.BpmnVariables;
import org.kie.kogito.process.impl.DefaultProcessEventListenerConfig;
import org.kie.kogito.process.impl.DefaultWorkItemHandlerConfig;
import org.kie.kogito.process.impl.StaticProcessConfig;
import org.kie.kogito.process.workitems.impl.DefaultKogitoWorkItemHandler;
import org.kie.kogito.services.uow.CollectingUnitOfWorkFactory;
import org.kie.kogito.services.uow.DefaultUnitOfWorkManager;

/**
 * Self-checking test of ProcessReader: what it refuses, and that what it accepts runs in memory. A plain program,
 * like ConditionCheck. It needs the application's libraries on the class path and takes no database.
 */
final class ProcessCheck {

    private static int checked;
    private static int failed;
    private static String good;
    private static final List<String> done = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        try (var in = ProcessCheck.class.getResourceAsStream("/journal-approval.bpmn")) {
            good = new String(in.readAllBytes());
        }
        accepted("the example", good);
        runs();
        flows();

        // Code in the places BPMN allows it.
        refused("script task", "<endEvent id=\"posted\"/>", "<endEvent id=\"posted\"/><scriptTask id=\"s\"><script>System.exit(0);</script></scriptTask>", "'scriptTask' is not allowed");
        refused("entry script", "<userTask id=\"first-approval\" name=\"First approval\"/>",
                "<userTask id=\"first-approval\"><extensionElements><drools:onEntry-script><drools:script>System.exit(0);</drools:script></drools:onEntry-script></extensionElements></userTask>", "not allowed");
        refused("expression in a data mapping", "<userTask id=\"first-approval\" name=\"First approval\"/>",
                "<userTask id=\"first-approval\"><dataInputAssociation><assignment><from>#{java.lang.System.exit(0)}</from></assignment></dataInputAssociation></userTask>", "not allowed");
        refused("timer", "<startEvent id=\"submitted\"/>", "<startEvent id=\"submitted\"><timerEventDefinition/></startEvent>", "not allowed");
        refused("boundary event", "<endEvent id=\"posted\"/>", "<endEvent id=\"posted\"/><boundaryEvent id=\"b\"/>", "not allowed");
        refused("parallel gateway", "<exclusiveGateway id=\"to-post\"/>", "<parallelGateway id=\"to-post\"/>", "not allowed");
        refused("sub-process", "<endEvent id=\"posted\"/>", "<endEvent id=\"posted\"/><subProcess id=\"sub\"/>", "not allowed");
        refused("imports", "<documentation>", "<extensionElements/><documentation>", "not allowed");
        refused("repeated step", "<userTask id=\"first-approval\" name=\"First approval\"/>",
                "<userTask id=\"first-approval\"><multiInstanceLoopCharacteristics/></userTask>", "not allowed");
        refused("Java condition", "decision = \"rejected\"", "return System.getProperty(\"x\") == null;", "condition on line 'rejected-1'");
        refused("doctype", "<definitions ", "<!DOCTYPE definitions [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><definitions ", "not readable XML");

        // Names the application does not have.
        refused("unknown action", "drools:taskName=\"PostJournal\"", "drools:taskName=\"DeleteEverything\"", "must name an action");
        refused("unknown waiting step", "<endEvent id=\"posted\"/>", "<endEvent id=\"posted\"/><userTask id=\"manager-review\"/>", "does not know the waiting step");
        refused("unknown value", "secondNeeded = true", "foreign = true", "unknown value 'foreign'");
        refused("wrong type", "secondNeeded = true", "secondNeeded = \"yes\"", "cannot be compared");
        refused("unknown declared value", "<startEvent id=\"submitted\"/>", "<property id=\"colour\"/><startEvent id=\"submitted\"/>", "supplies no value");

        // Shape.
        refused("fork without default", " default=\"no-second\"", "", "must name one of its two lines");
        refused("both lines conditioned", "<sequenceFlow id=\"no-second\" sourceRef=\"second-needed\" targetRef=\"to-post\"/>",
                "<sequenceFlow id=\"no-second\" sourceRef=\"second-needed\" targetRef=\"to-post\"><conditionExpression>secondNeeded = false</conditionExpression></sequenceFlow>", "none on its default");
        refused("condition outside a fork", "<sequenceFlow id=\"f1\" sourceRef=\"submitted\" targetRef=\"first-approval\"/>",
                "<sequenceFlow id=\"f1\" sourceRef=\"submitted\" targetRef=\"first-approval\"><conditionExpression>amount > 1</conditionExpression></sequenceFlow>", "only the lines leaving a fork");
        refused("line to nowhere", "targetRef=\"posted\"", "targetRef=\"nowhere\"", "must join two steps");
        refused("same id twice", "<endEvent id=\"returned\"/>", "<endEvent id=\"posted\"/>", "two elements have the id");
        refused("quote in an id", "<endEvent id=\"returned\"/>", "<endEvent id=\"a&quot;b\"/>", "needs an id");
        refused("step not joined", "<endEvent id=\"posted\"/>", "<endEvent id=\"posted\"/><endEvent id=\"lost\"/>", "'lost' has 0 lines in");
        refused("rejection ends without settling", "<task id=\"return\" drools:taskName=\"ReturnToDraft\"/>",
                "<exclusiveGateway id=\"return\"/>", "'return' has 1 lines in");
        shape("end without settling", """
                <startEvent id="s"/><userTask id="first-approval"/><endEvent id="e"/>
                <sequenceFlow id="a" sourceRef="s" targetRef="first-approval"/>
                <sequenceFlow id="b" sourceRef="first-approval" targetRef="e"/>""", "without [PostJournal, ReturnToDraft]");
        shape("approval after posting", """
                <startEvent id="s"/><task id="p" drools:taskName="PostJournal"/><userTask id="first-approval"/><endEvent id="e"/>
                <sequenceFlow id="a" sourceRef="s" targetRef="p"/>
                <sequenceFlow id="b" sourceRef="p" targetRef="first-approval"/>
                <sequenceFlow id="c" sourceRef="first-approval" targetRef="e"/>""", "nothing may follow PostJournal");
        shape("loop with nobody to wait for", """
                <startEvent id="s"/><exclusiveGateway id="join"/><exclusiveGateway id="again" default="out"/>
                <task id="p" drools:taskName="PostJournal"/><endEvent id="e"/>
                <sequenceFlow id="a" sourceRef="s" targetRef="join"/>
                <sequenceFlow id="b" sourceRef="join" targetRef="again"/>
                <sequenceFlow id="back" sourceRef="again" targetRef="join"><conditionExpression>amount > 1</conditionExpression></sequenceFlow>
                <sequenceFlow id="out" sourceRef="again" targetRef="p"/>
                <sequenceFlow id="d" sourceRef="p" targetRef="e"/>""", "loop with no waiting step");
        try {
            ProcessReader.read("transfer-stock", 1, good);
            check(false, "a process without Java code should be refused");
        } catch (ProcessReader.Refused refused) {
            check(refused.getMessage().contains("no code for a process"), refused.getMessage());
        }

        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** What a person is shown must say the same as what runs. */
    private static void flows() {
        ProcessReader.Flow flow = ProcessReader.flow("journal-approval", good);
        Map<String, ProcessReader.FlowStep> steps = new HashMap<>();
        flow.steps().forEach(step -> steps.put(step.id(), step));
        Map<String, ProcessReader.FlowLine> lines = new HashMap<>();
        flow.lines().forEach(line -> lines.put(line.id(), line));
        check(steps.get("second-needed").kind().equals("fork") && steps.get("to-post").kind().equals("join")
                && steps.get("post").action().equals("PostJournal"), "kinds and actions: " + flow.steps());
        check(lines.get("no-second").otherwise() && !lines.get("needs-second").otherwise()
                && lines.get("needs-second").condition().equals("secondNeeded = true"), "conditions and defaults");
        List<String> said = flow.routes().stream().map(route -> route.lines().stream()
                .map(id -> steps.get(lines.get(id).to()))
                .filter(step -> step.kind().equals("wait") || step.kind().equals("action"))
                .map(step -> step.action() == null ? step.id() : step.action())
                .collect(java.util.stream.Collectors.joining(" > "))).toList();
        check(said.equals(List.of("first-approval > ReturnToDraft", "first-approval > second-approval > ReturnToDraft",
                "first-approval > second-approval > PostJournal", "first-approval > PostJournal")) && !flow.moreRoutes(),
                "routes: " + said);

        // A loop through a waiting step is shown once, as going back.
        ProcessReader.Flow loop = ProcessReader.flow("journal-approval", good.substring(0, good.indexOf("<process")) + """
                <process id="p"><startEvent id="s"/><exclusiveGateway id="join"/><userTask id="first-approval"/>
                <exclusiveGateway id="again" default="out"/><task id="p" drools:taskName="PostJournal"/><endEvent id="e"/>
                <sequenceFlow id="a" sourceRef="s" targetRef="join"/>
                <sequenceFlow id="b" sourceRef="join" targetRef="first-approval"/>
                <sequenceFlow id="c" sourceRef="first-approval" targetRef="again"/>
                <sequenceFlow id="back" sourceRef="again" targetRef="join"><conditionExpression>decision = "rejected"</conditionExpression></sequenceFlow>
                <sequenceFlow id="out" sourceRef="again" targetRef="p"/>
                <sequenceFlow id="d" sourceRef="p" targetRef="e"/></process></definitions>""");
        check(loop.routes().size() == 2 && "join".equals(loop.routes().getFirst().backTo())
                && loop.routes().get(1).backTo() == null, "loop routes: " + loop.routes());
    }

    /** Every way through the example, in memory. */
    private static void runs() {
        BpmnProcess process = load(7, good);
        check(process.id().equals("journal-approval") && process.version().equals("7"), "id and version are the platform's");
        path(process, "small, approved", "posted by PostJournal", List.of("first-approval"),
                Map.of("decision", "approved", "secondNeeded", false));
        path(process, "large, two approvals", "posted by PostJournal", List.of("first-approval", "second-approval"),
                Map.of("decision", "approved", "secondNeeded", true), Map.of("decision", "approved"));
        path(process, "rejected at once", "posted by ReturnToDraft", List.of("first-approval"), Map.of("decision", "rejected"));
        path(process, "rejected at second", "posted by ReturnToDraft", List.of("first-approval", "second-approval"),
                Map.of("decision", "approved", "secondNeeded", true), Map.of("decision", "rejected"));

        // A condition on a money value, and a value nobody supplied.
        BpmnProcess byAmount = load(8, good.replace("secondNeeded = true", "amount > 500000000"));
        path(byAmount, "by amount, large", "posted by PostJournal", List.of("first-approval", "second-approval"),
                Map.of("decision", "approved"), Map.of("decision", "approved"));
        ProcessInstance<BpmnVariables> instance = start(process);
        instance.completeWorkItem(instance.workItems().getFirst().getId(), Map.of("decision", "approved"));
        check(instance.error().isPresent() && instance.error().get().errorMessage().contains("no value for 'secondNeeded'"),
                "a missing value must be an error, got status " + instance.status());
    }

    @SafeVarargs
    private static void path(BpmnProcess process, String title, String result, List<String> waits, Map<String, Object>... answers) {
        done.clear();
        ProcessInstance<BpmnVariables> instance = start(process);
        List<String> seen = new ArrayList<>();
        for (Map<String, Object> answer : answers) {
            var item = instance.workItems().getFirst();
            seen.add((String) item.getParameters().get("TaskName"));
            instance.completeWorkItem(item.getId(), new HashMap<>(answer));
        }
        check(seen.equals(waits) && done.equals(List.of(result.substring("posted by ".length())))
                && instance.status() == ProcessInstance.STATE_COMPLETED,
                title + ": waited " + seen + ", ran " + done + ", status " + instance.status()
                        + instance.error().map(e -> " " + e.errorMessage()).orElse(""));
    }

    private static ProcessInstance<BpmnVariables> start(BpmnProcess process) {
        var instance = process.createInstance(BpmnVariables.create(new HashMap<>(Map.of("amount",
                new java.math.BigDecimal("800000000.00")))));
        instance.start();
        return instance;
    }

    private static BpmnProcess load(int version, String bpmn) {
        DefaultWorkItemHandlerConfig handlers = new DefaultWorkItemHandlerConfig();
        handlers.register("Human Task", new DefaultKogitoWorkItemHandler() { });
        for (String action : List.of("PostJournal", "ReturnToDraft")) {
            handlers.register(action, new DefaultKogitoWorkItemHandler() {
                @Override
                public Optional<WorkItemTransition> activateWorkItemHandler(KogitoWorkItemManager manager,
                        KogitoWorkItemHandler handler, KogitoWorkItem item, WorkItemTransition transition) {
                    done.add(action);
                    return Optional.of(handler.completeTransition(item.getPhaseStatus(), Map.of()));
                }
            });
        }
        StaticProcessConfig config = new StaticProcessConfig(handlers, new DefaultProcessEventListenerConfig(),
                new DefaultUnitOfWorkManager(new CollectingUnitOfWorkFactory()));
        BpmnProcess process = new BpmnProcess(ProcessReader.read("journal-approval", version, bpmn), config,
                new org.kie.kogito.StaticApplication(new org.kie.kogito.StaticConfig(org.kie.kogito.Addons.EMTPY, config)));
        process.activate();
        return process;
    }

    private static void accepted(String title, String bpmn) {
        try {
            ProcessReader.read("journal-approval", 1, bpmn);
            check(true, "");
        } catch (RuntimeException e) {
            check(false, title + " was refused: " + e.getMessage());
        }
    }

    /** A whole process of our own, given its inside. */
    private static void shape(String title, String inside, String because) {
        refusedText(title, good.substring(0, good.indexOf("<process"))
                + "<process id=\"p\">" + inside + "</process></definitions>", because);
    }

    /** The example with one thing changed. */
    private static void refused(String title, String find, String put, String because) {
        if (!good.contains(find)) {
            check(false, title + ": the test's own text was not found: " + find);
            return;
        }
        refusedText(title, good.replaceFirst(java.util.regex.Pattern.quote(find), java.util.regex.Matcher.quoteReplacement(put)),
                because);
    }

    private static void refusedText(String title, String bpmn, String because) {
        try {
            ProcessReader.read("journal-approval", 1, bpmn);
            check(false, title + " should be refused");
        } catch (ProcessReader.Refused refused) {
            check(refused.getMessage().contains(because), title + " refused for another reason: " + refused.getMessage());
            System.out.println("refused " + title + ": " + refused.getMessage());
        } catch (Throwable other) {
            check(false, title + " crashed: " + other);
        }
    }

    private static void check(boolean ok, String message) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + message);
        }
    }
}
