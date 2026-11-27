package dev.superengineer.platform;

import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.jbpm.bpmn2.xml.BPMNDISemanticModule;
import org.jbpm.bpmn2.xml.BPMNExtensionsSemanticModule;
import org.jbpm.bpmn2.xml.BPMNSemanticModule;
import org.jbpm.compiler.xml.XmlProcessReader;
import org.jbpm.compiler.xml.core.SemanticModules;
import org.jbpm.process.instance.impl.ReturnValueConstraintEvaluator;
import org.jbpm.workflow.core.node.Split;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Turns saved BPMN into a process jBPM can run, refusing anything not listed here.
 *
 * <p>The author's text is never given to jBPM. It is read into a few steps and lines, checked, and written out
 * again by us. BPMN can carry code in many places (scripts, data mappings, entry actions); none of them can get
 * through, because only what is read here is written out.
 */
final class ProcessReader {

    /** Why a process was refused. */
    static final class Refused extends IllegalArgumentException {
        Refused(String message) {
            super(message);
        }
    }

    private static final String BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL";
    private static final String DIAGRAM = "http://www.omg.org/spec/BPMN/20100524/DI";
    private static final String DROOLS = "http://www.jboss.org/drools";
    private static final Pattern ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,99}");
    private static final int MAX_STEPS = 100;

    private static final Map<Condition.Type, List<String>> JAVA_TYPES = Map.of(
            Condition.Type.NUMBER, List.of("java.math.BigDecimal", "BigDecimal", "java.lang.Long", "Long"),
            Condition.Type.TEXT, List.of("java.lang.String", "String"),
            Condition.Type.BOOLEAN, List.of("java.lang.Boolean", "Boolean"));

    private enum Kind { START, WAIT, ACTION, FORK, END }

    private record Step(String id, Kind kind, String action, String otherwise) {}

    private record Line(String id, String from, String to, String condition) {}

    private final String name;
    private final ProcessContract contract;
    private final Map<String, Step> steps = new LinkedHashMap<>();
    private final Map<String, Line> lines = new LinkedHashMap<>();
    private final Map<String, Condition> conditions = new HashMap<>();

    private ProcessReader(String name, ProcessContract contract) {
        this.name = name;
        this.contract = contract;
    }

    /** What was read from a process, for showing it to a person. */
    record Flow(List<FlowStep> steps, List<FlowLine> lines, List<Route> routes, boolean moreRoutes) {}

    /** @param kind start, wait, action, fork, join or end */
    record FlowStep(String id, String kind, String action) {}

    /** @param otherwise true for the line a fork takes when its condition is not met */
    record FlowLine(String id, String from, String to, String condition, boolean otherwise) {}

    /**
     * One way through, as line ids from the start.
     *
     * @param backTo the step already passed that this way returns to, or null if it reaches an end
     */
    record Route(List<String> lines, String backTo) {}

    private static final int MAX_ROUTES = 50;

    /** The steps, lines and every way through, from the same reading and checks that running uses. */
    static Flow flow(String name, String bpmn) {
        ProcessReader reader = checked(name, bpmn);
        List<FlowStep> shown = reader.steps.values().stream().map(step -> new FlowStep(step.id(),
                step.kind() != Kind.FORK ? step.kind().name().toLowerCase() : step.otherwise().isEmpty() ? "join" : "fork",
                step.action())).toList();
        List<FlowLine> joined = reader.lines.values().stream().map(line -> new FlowLine(line.id(), line.from(), line.to(),
                line.condition(), line.id().equals(reader.steps.get(line.from()).otherwise()))).toList();
        String start = reader.steps.values().stream().filter(s -> s.kind() == Kind.START).findFirst().orElseThrow().id();
        List<Route> routes = new ArrayList<>();
        boolean complete = reader.routes(start, new ArrayList<>(), new LinkedHashSet<>(List.of(start)), routes);
        return new Flow(shown, joined, routes, !complete);
    }

    /** Depth first, the conditioned line of a fork before its default. False once there are too many to list. */
    private boolean routes(String at, List<String> taken, Set<String> passed, List<Route> routes) {
        if (steps.get(at).kind() == Kind.END) {
            return add(routes, new Route(List.copyOf(taken), null));
        }
        for (Line line : from(at).stream().sorted((a, b) -> Boolean.compare(a.condition() == null, b.condition() == null))
                .toList()) {
            taken.add(line.id());
            boolean more;
            if (passed.add(line.to())) {
                more = routes(line.to(), taken, passed, routes);
                passed.remove(line.to());
            } else {
                more = add(routes, new Route(List.copyOf(taken), line.to()));
            }
            taken.removeLast();
            if (!more) {
                return false;
            }
        }
        return true;
    }

    private static boolean add(List<Route> routes, Route route) {
        return routes.size() < MAX_ROUTES && routes.add(route);
    }

    /** The process, ready to run, with the id and version the platform gives it. */
    static org.kie.api.definition.process.Process read(String name, int version, String bpmn) {
        return checked(name, bpmn).build(version);
    }

    private static ProcessReader checked(String name, String bpmn) {
        ProcessContract contract = ProcessContract.ALL.get(name);
        if (contract == null) {
            throw new Refused("the application has no code for a process called '" + name + "'; it has: "
                    + ProcessContract.ALL.keySet().stream().sorted().toList());
        }
        ProcessReader reader = new ProcessReader(name, contract);
        reader.readXml(bpmn);
        reader.checkShape();
        reader.checkPaths();
        return reader;
    }

    // Reading

    private void readXml(String bpmn) {
        Element root = parse(bpmn);
        if (!is(root, BPMN, "definitions")) {
            throw new Refused("the document must be BPMN 2.0 definitions in the namespace " + BPMN);
        }
        Map<String, String> types = new HashMap<>();
        List<Element> processes = new ArrayList<>();
        for (Element child : children(root)) {
            if (is(child, BPMN, "itemDefinition")) {
                types.put(child.getAttribute("id"), child.getAttribute("structureRef"));
            } else if (is(child, BPMN, "process")) {
                processes.add(child);
            } else if (!is(child, BPMN, "documentation") && !is(child, DIAGRAM, "BPMNDiagram")) {
                throw notAllowed(child);
            }
        }
        if (processes.size() != 1) {
            throw new Refused("the document must hold exactly one process");
        }
        for (Element element : children(processes.getFirst())) {
            if (is(element, BPMN, "documentation")) {
                continue;
            }
            if (is(element, BPMN, "property")) {
                checkProperty(element, types);
            } else if (is(element, BPMN, "sequenceFlow")) {
                readLine(element);
            } else {
                readStep(element);
            }
        }
    }

    private static Element parse(String bpmn) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            // No DOCTYPE, so no entities that read files or call out.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new InputSource(new StringReader(bpmn))).getDocumentElement();
        } catch (Exception e) {
            throw new Refused("not readable XML: " + e.getMessage());
        }
    }

    /** Declaring values is optional; a declaration must agree with the application. */
    private void checkProperty(Element property, Map<String, String> types) {
        String value = property.getAttribute("id");
        Condition.Type type = contract.values().get(value);
        if (type == null) {
            throw new Refused("the application supplies no value called '" + value + "'; it supplies: "
                    + contract.values().keySet().stream().sorted().toList());
        }
        String declared = types.get(property.getAttribute("itemSubjectRef"));
        if (declared != null && !JAVA_TYPES.get(type).contains(declared)) {
            throw new Refused("'" + value + "' is " + type.name().toLowerCase() + ", not " + declared);
        }
    }

    private void readStep(Element element) {
        Kind kind = is(element, BPMN, "startEvent") ? Kind.START
                : is(element, BPMN, "userTask") ? Kind.WAIT
                : is(element, BPMN, "task") ? Kind.ACTION
                : is(element, BPMN, "exclusiveGateway") ? Kind.FORK
                : is(element, BPMN, "endEvent") ? Kind.END : null;
        if (kind == null) {
            throw notAllowed(element);
        }
        // Event definitions (timers, signals), loops and scripts are all child elements.
        for (Element child : children(element)) {
            if (!is(child, BPMN, "incoming") && !is(child, BPMN, "outgoing") && !is(child, BPMN, "documentation")) {
                throw notAllowed(child);
            }
        }
        String id = id(element);
        String action = null;
        if (kind == Kind.WAIT && !contract.steps().contains(id)) {
            throw new Refused("the application does not know the waiting step '" + id + "'; it knows: "
                    + contract.steps().stream().sorted().toList());
        }
        if (kind == Kind.ACTION) {
            action = element.getAttributeNS(DROOLS, "taskName");
            if (!contract.actions().contains(action)) {
                throw new Refused("task '" + id + "' must name an action in drools:taskName; the application has: "
                        + contract.actions().stream().sorted().toList());
            }
        }
        if (steps.put(id, new Step(id, kind, action, element.getAttribute("default"))) != null) {
            throw new Refused("two elements have the id '" + id + "'");
        }
        if (steps.size() > MAX_STEPS) {
            throw new Refused("more than " + MAX_STEPS + " steps");
        }
    }

    private void readLine(Element element) {
        String id = id(element);
        String condition = null;
        for (Element child : children(element)) {
            if (is(child, BPMN, "conditionExpression") && condition == null) {
                if (!children(child).isEmpty()) {
                    throw new Refused("the condition on line '" + id + "' must be plain text");
                }
                condition = child.getTextContent().strip();
            } else if (!is(child, BPMN, "documentation")) {
                throw notAllowed(child);
            }
        }
        Line line = new Line(id, element.getAttribute("sourceRef"), element.getAttribute("targetRef"), condition);
        if (lines.put(id, line) != null || lines.size() > 2 * MAX_STEPS) {
            throw new Refused("two lines have the id '" + id + "', or there are too many lines");
        }
    }

    // Checking

    private void checkShape() {
        for (Line line : lines.values()) {
            if (!steps.containsKey(line.from()) || !steps.containsKey(line.to())) {
                throw new Refused("line '" + line.id() + "' must join two steps of this process");
            }
            if (steps.containsKey(line.id())) {
                throw new Refused("a line and a step both have the id '" + line.id() + "'");
            }
        }
        if (count(Kind.START) != 1 || count(Kind.END) == 0) {
            throw new Refused("a process needs exactly one start and at least one end");
        }
        for (Step step : steps.values()) {
            long in = lines.values().stream().filter(l -> l.to().equals(step.id())).count();
            List<Line> out = from(step.id());
            boolean fork = step.kind() == Kind.FORK && in == 1 && out.size() == 2;
            boolean ok = switch (step.kind()) {
                case START -> in == 0 && out.size() == 1;
                case WAIT, ACTION -> in == 1 && out.size() == 1;
                case END -> in == 1 && out.isEmpty();
                case FORK -> fork || in >= 2 && out.size() == 1;
            };
            if (!ok) {
                throw new Refused("'" + step.id() + "' has " + in + " lines in and " + out.size() + " out. A step has one"
                        + " in and one out; a gateway either forks (1 in, 2 out) or joins (2 or more in, 1 out); join with"
                        + " a gateway before a step or an end");
            }
            if (fork) {
                checkFork(step, out);
            } else if (!step.otherwise().isEmpty() || out.stream().anyMatch(l -> l.condition() != null)) {
                throw new Refused("only the lines leaving a fork may have a condition or be the default: '" + step.id() + "'");
            }
        }
    }

    /** One line has a condition and the other is the default, so every case has exactly one way on. */
    private void checkFork(Step fork, List<Line> out) {
        Line otherwise = out.stream().filter(l -> l.id().equals(fork.otherwise())).findFirst().orElseThrow(
                () -> new Refused("fork '" + fork.id() + "' must name one of its two lines in default=\"...\""));
        Line asked = out.get(0) == otherwise ? out.get(1) : out.get(0);
        if (otherwise.condition() != null || asked.condition() == null) {
            throw new Refused("fork '" + fork.id() + "' needs a condition on one line and none on its default line");
        }
        try {
            conditions.put(asked.id(), Condition.parse(asked.condition(), contract.values()));
        } catch (Condition.Refused refused) {
            throw new Refused("condition on line '" + asked.id() + "': " + refused.getMessage());
        }
    }

    private void checkPaths() {
        String start = steps.values().stream().filter(s -> s.kind() == Kind.START).findFirst().orElseThrow().id();
        Set<String> reached = reach(start, step -> true);
        for (Step step : steps.values()) {
            if (!reached.contains(step.id())) {
                throw new Refused("'" + step.id() + "' cannot be reached from the start");
            }
            if (reach(step.id(), s -> true).stream().noneMatch(id -> steps.get(id).kind() == Kind.END)) {
                throw new Refused("from '" + step.id() + "' no end can be reached");
            }
            // A loop that never waits for a person would run for ever.
            if (step.kind() != Kind.WAIT && from(step.id()).stream()
                    .anyMatch(l -> reach(l.to(), s -> s.kind() != Kind.WAIT).contains(step.id()))) {
                throw new Refused("'" + step.id() + "' is in a loop with no waiting step");
            }
        }
        // Ends that can be reached without passing a finishing action.
        for (String id : reach(start, s -> !finishes(s))) {
            if (steps.get(id).kind() == Kind.END) {
                throw new Refused("end '" + id + "' can be reached without " + contract.finishing().stream().sorted().toList()
                        + ", which would leave the matter unsettled");
            }
        }
        for (Step step : steps.values()) {
            if (finishes(step)) {
                for (String id : reach(from(step.id()).getFirst().to(), s -> true)) {
                    Kind kind = steps.get(id).kind();
                    if (kind == Kind.WAIT || kind == Kind.ACTION) {
                        throw new Refused("nothing may follow " + step.action() + " but an end, and '" + id + "' does");
                    }
                }
            }
        }
    }

    private boolean finishes(Step step) {
        return step.kind() == Kind.ACTION && contract.finishing().contains(step.action());
    }

    /** The steps reached from one, going on only through steps that pass. Includes the first. */
    private Set<String> reach(String first, Predicate<Step> goOn) {
        Set<String> seen = new LinkedHashSet<>(List.of(first));
        Deque<String> queue = new ArrayDeque<>(List.of(first));
        while (!queue.isEmpty()) {
            String id = queue.pop();
            if (!goOn.test(steps.get(id))) {
                continue;
            }
            for (Line line : from(id)) {
                if (seen.add(line.to())) {
                    queue.add(line.to());
                }
            }
        }
        return seen;
    }

    private List<Line> from(String id) {
        return lines.values().stream().filter(l -> l.from().equals(id)).toList();
    }

    private long count(Kind kind) {
        return steps.values().stream().filter(s -> s.kind() == kind).count();
    }

    // Building

    private org.kie.api.definition.process.Process build(int version) {
        String clean = write(version);
        org.kie.api.definition.process.Process process;
        try {
            SemanticModules modules = new SemanticModules();
            modules.addSemanticModule(new BPMNSemanticModule());
            modules.addSemanticModule(new BPMNExtensionsSemanticModule());
            modules.addSemanticModule(new BPMNDISemanticModule());
            process = new XmlProcessReader(modules, Thread.currentThread().getContextClassLoader())
                    .read(new StringReader(clean)).getFirst();
        } catch (Exception e) {
            throw new Refused("jBPM cannot load it: " + e.getMessage());
        }
        attach((org.jbpm.workflow.core.WorkflowProcess) process);
        return process;
    }

    /** Our own copy of the process. Every id and name in it was checked above, and conditions are not written. */
    private String write(int version) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<definitions xmlns=\"").append(BPMN).append("\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"")
                .append(" xmlns:drools=\"").append(DROOLS).append("\" id=\"d\" targetNamespace=\"").append(DROOLS).append("\">\n");
        contract.values().forEach((value, type) -> xml.append("<itemDefinition id=\"type_").append(value)
                .append("\" structureRef=\"").append(JAVA_TYPES.get(type).getFirst()).append("\"/>\n"));
        xml.append("<process id=\"").append(name).append("\" name=\"").append(name).append("\" isExecutable=\"true\"")
                .append(" drools:packageName=\"dev.superengineer.run\" drools:version=\"").append(version).append("\">\n");
        contract.values().keySet().forEach(value -> xml.append("<property id=\"").append(value)
                .append("\" itemSubjectRef=\"type_").append(value).append("\"/>\n"));

        for (Step step : steps.values()) {
            String id = step.id();
            switch (step.kind()) {
                case START -> xml.append("<startEvent id=\"").append(id).append("\"/>\n");
                case END -> xml.append("<endEvent id=\"").append(id).append("\"/>\n");
                case ACTION -> xml.append("<task id=\"").append(id).append("\" name=\"").append(step.action())
                        .append("\" drools:taskName=\"").append(step.action()).append("\"/>\n");
                case FORK -> {
                    boolean forks = !step.otherwise().isEmpty();
                    xml.append("<exclusiveGateway id=\"").append(id).append("\" gatewayDirection=\"")
                            .append(forks ? "Diverging\" default=\"" + step.otherwise() : "Converging").append("\"/>\n");
                }
                case WAIT -> writeWait(xml, id);
            }
        }
        for (Line line : lines.values()) {
            xml.append("<sequenceFlow id=\"").append(line.id()).append("\" sourceRef=\"").append(line.from())
                    .append("\" targetRef=\"").append(line.to()).append('"');
            // A placeholder, replaced by our condition once jBPM has read it.
            xml.append(line.condition() == null ? "/>\n" : "><conditionExpression xsi:type=\"tFormalExpression\""
                    + " language=\"http://www.mvel.org/2.0\">false</conditionExpression></sequenceFlow>\n");
        }
        return xml.append("</process>\n</definitions>\n").toString();
    }

    private void writeWait(StringBuilder xml, String id) {
        xml.append("<userTask id=\"").append(id).append("\" name=\"").append(id).append("\"><ioSpecification>")
                .append("<dataInput id=\"").append(id).append("_TaskName\" name=\"TaskName\"/>");
        contract.stepResults().forEach(value -> xml.append("<dataOutput id=\"").append(id).append('_').append(value)
                .append("\" name=\"").append(value).append("\"/>"));
        xml.append("<inputSet><dataInputRefs>").append(id).append("_TaskName</dataInputRefs></inputSet><outputSet>");
        contract.stepResults().forEach(value -> xml.append("<dataOutputRefs>").append(id).append('_').append(value)
                .append("</dataOutputRefs>"));
        xml.append("</outputSet></ioSpecification><dataInputAssociation><targetRef>").append(id)
                .append("_TaskName</targetRef><assignment><from>").append(id).append("</from><to>").append(id)
                .append("_TaskName</to></assignment></dataInputAssociation>");
        contract.stepResults().forEach(value -> xml.append("<dataOutputAssociation><sourceRef>").append(id).append('_')
                .append(value).append("</sourceRef><targetRef>").append(value).append("</targetRef></dataOutputAssociation>"));
        xml.append("</userTask>\n");
    }

    /** Gives each fork line its condition. Without this jBPM would not evaluate ours. */
    private void attach(org.jbpm.workflow.core.WorkflowProcess process) {
        int attached = 0;
        for (var node : process.getNodes()) {
            if (!(node instanceof Split split)) {
                continue;
            }
            for (var connections : node.getOutgoingConnections().values()) {
                for (var connection : List.copyOf(connections)) {
                    Condition condition = conditions.get((String) connection.getMetaData().get("UniqueId"));
                    if (condition == null) {
                        continue;
                    }
                    var old = split.getConstraints(connection).iterator().next();
                    var constraint = new ReturnValueConstraintEvaluator();
                    constraint.setConstraint(condition.toString());
                    constraint.setName(old.getName());
                    constraint.setType(old.getType());
                    constraint.setDialect(old.getDialect());
                    constraint.setPriority(old.getPriority());
                    constraint.setEvaluator(context -> {
                        Map<String, Object> values = new HashMap<>();
                        contract.values().keySet().forEach(value -> values.put(value, context.getVariable(value)));
                        return condition.test(values);
                    });
                    split.removeConstraint(connection);
                    split.setConstraint(connection, constraint);
                    attached++;
                }
            }
        }
        if (attached != conditions.size()) {
            throw new IllegalStateException("attached " + attached + " of " + conditions.size() + " conditions");
        }
    }

    // XML helpers

    private static String id(Element element) {
        String id = element.getAttribute("id");
        if (!ID.matcher(id).matches()) {
            throw new Refused("every " + element.getLocalName() + " needs an id of letters, digits, '_', '.' or '-',"
                    + " not '" + id + "'");
        }
        return id;
    }

    private static boolean is(Element element, String namespace, String name) {
        return namespace.equals(element.getNamespaceURI()) && name.equals(element.getLocalName());
    }

    private static List<Element> children(Element parent) {
        List<Element> elements = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element) {
                elements.add(element);
            }
        }
        return elements;
    }

    private static Refused notAllowed(Element element) {
        return new Refused("'" + element.getTagName() + "' is not allowed. A process may hold a start, waiting steps"
                + " (userTask), actions (task), exclusive gateways, ends and the lines between them");
    }
}
