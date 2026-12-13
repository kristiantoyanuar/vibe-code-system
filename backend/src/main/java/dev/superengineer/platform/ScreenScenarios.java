package dev.superengineer.platform;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The scenario format of a screen and its reader (docs/screens-design.md, "Tests and the gate"). A scenario is data
 * that the browser add-on's runner follows, one read only step at a time. Read as strictly as a page: an unknown key,
 * step or value is an error that names it, so a misspelling is not a silent miss. That the role, the requirement codes
 * and the screens it opens exist is checked by the caller, which knows them.
 */
final class ScreenScenarios {

    /** The file is {@code tests/<name>.json}; the same name rules as a service's stored scenario. */
    static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9_-]{0,59}");
    static final int MAX_STEPS = 30;
    static final int MAX_SCENARIOS = 20;
    static final int MAX_SIZE = 16 * 1024;
    static final int MAX_TEXT = 200;

    private static final Pattern PARAM = Pattern.compile("[a-z][A-Za-z0-9]{0,29}");
    private static final Pattern ROLE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,49}");
    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,29}");
    private static final Pattern CONTROL = Pattern.compile("\\p{Cntrl}");

    private static final Set<String> KEYS = Set.of("name", "role", "proves", "params", "steps");
    private static final Set<String> EXPECTS = Set.of("visible", "notVisible", "rows", "column", "available");

    private static final ObjectMapper JSON = JsonMapper.builder().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build();

    /**
     * One scenario: its name, the role it signs in as, the requirement codes it proves, the values the screen under
     * test is opened with, the steps as written, the screens its steps open, and its stored text.
     */
    record Scenario(String name, String role, List<String> proves, Map<String, String> params, List<JsonNode> steps,
            List<String> opens, String text) {}

    /** What the reader found: {@code errors} is empty for a good scenario, which is then {@code scenario}. */
    record Read(List<String> errors, Scenario scenario) {}

    private ScreenScenarios() {}

    /** The canonical text of a scenario, as it is stored and written to Git (a scenario is indented like a page). */
    static String text(JsonNode node) {
        return Screens.text(node);
    }

    static boolean validName(String name) {
        return name != null && NAME.matcher(name).matches();
    }

    /** Reads the file {@code tests/<fileName>.json}. The scenario's name must be the file's. */
    static Read read(String fileName, String content) {
        if (content == null || content.isBlank()) {
            return failed("the scenario is required: one JSON object {name, role, proves, steps}");
        }
        if (content.length() > MAX_SIZE) {
            return failed("the scenario is " + content.length() + " characters; the limit is " + MAX_SIZE);
        }
        try {
            return read(fileName, JSON.readTree(content));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return failed("not valid JSON: " + e.getOriginalMessage());
        }
    }

    static Read read(String fileName, JsonNode root) {
        List<String> errors = new ArrayList<>();
        if (root == null || !root.isObject()) {
            return failed("a scenario is one JSON object {name, role, proves, steps}");
        }
        for (Iterator<String> keys = root.fieldNames(); keys.hasNext();) {
            String key = keys.next();
            if (!KEYS.contains(key)) {
                errors.add(key + ": unknown key (a scenario has name, role, proves, params and steps)");
            }
        }
        String name = text(root, "name", true, errors, 60);
        if (name != null && !NAME.matcher(name).matches()) {
            errors.add("name: '" + name + "' is up to 60 lower case letters, digits, - and _");
        } else if (name != null && fileName != null && !name.equals(fileName)) {
            errors.add("name: '" + name + "' must be the file's name '" + fileName + "' (tests/" + fileName + ".json)");
        }
        String role = text(root, "role", true, errors, 50);
        if (role != null && !ROLE.matcher(role).matches()) {
            errors.add("role: '" + role + "' is not a role code");
        }
        List<String> proves = new ArrayList<>();
        JsonNode codes = root.get("proves");
        if (codes == null || codes.isNull()) {
            errors.add("proves: required, a list of requirement codes (it may be empty)");
        } else if (!codes.isArray() || codes.size() > 30) {
            errors.add("proves: a list of up to 30 requirement codes");
        } else {
            for (int i = 0; i < codes.size(); i++) {
                String code = codes.get(i).isTextual() ? codes.get(i).asText() : null;
                if (code == null || !CODE.matcher(code).matches()) {
                    errors.add("proves[" + i + "]: not a requirement code");
                } else if (proves.contains(code)) {
                    errors.add("proves[" + i + "]: '" + code + "' is named twice");
                } else {
                    proves.add(code);
                }
            }
        }
        Map<String, String> params = params(root.get("params"), "params", errors);
        List<JsonNode> steps = new ArrayList<>();
        Set<String> opens = new LinkedHashSet<>();
        JsonNode list = root.get("steps");
        if (list == null || !list.isArray() || list.isEmpty() || list.size() > MAX_STEPS) {
            errors.add("steps: required, a list of 1 to " + MAX_STEPS + " steps");
        } else {
            for (int i = 0; i < list.size(); i++) {
                step(list.get(i), "steps[" + i + "]", errors, opens);
                steps.add(list.get(i));
            }
        }
        if (!errors.isEmpty()) {
            return new Read(List.copyOf(errors), null);
        }
        String text = text(root);
        if (text.length() > MAX_SIZE) {
            return failed("the scenario is " + text.length() + " characters; the limit is " + MAX_SIZE);
        }
        return new Read(List.of(), new Scenario(name, role, List.copyOf(proves), params, List.copyOf(steps),
                List.copyOf(opens), text));
    }

    private static Read failed(String error) {
        return new Read(List.of(error), null);
    }

    /**
     * A step is one of {@code open}, {@code expect} or {@code click}. Every one is read only: nothing here can write.
     * A click on something that would write is not refused at save (the screen may change), the runner reports it as
     * blocked. {@code optional} is allowed on a click only: it says a blocked write does not fail the scenario.
     */
    private static void step(JsonNode step, String at, List<String> errors, Set<String> opens) {
        if (step == null || !step.isObject()) {
            errors.add(at + ": a step is a JSON object");
            return;
        }
        List<String> verbs = new ArrayList<>();
        for (String verb : List.of("open", "expect", "click")) {
            if (step.has(verb)) {
                verbs.add(verb);
            }
        }
        if (verbs.size() != 1) {
            errors.add(at + ": a step has exactly one of open, expect, click");
            return;
        }
        String verb = verbs.getFirst();
        Set<String> allowed = switch (verb) {
            case "open" -> Set.of("open", "params");
            case "click" -> Set.of("click", "optional");
            default -> Set.of("expect");
        };
        for (Iterator<String> keys = step.fieldNames(); keys.hasNext();) {
            String key = keys.next();
            if (!allowed.contains(key)) {
                errors.add(at + "." + key + ": unknown key for a " + verb + " step");
            }
        }
        JsonNode value = step.get(verb);
        switch (verb) {
            case "open" -> {
                if (!value.isTextual() || !Screens.NAME.matcher(value.asText()).matches()) {
                    errors.add(at + ".open: a screen name, such as 'journal-detail'");
                } else {
                    opens.add(value.asText());
                }
                params(step.get("params"), at + ".params", errors);
            }
            case "click" -> {
                if (!value.isObject() || value.size() != 1 || !(value.has("row") || value.has("button"))) {
                    errors.add(at + ".click: {\"row\": 1} (the nth row of a list, which opens the row's screen) or "
                            + "{\"button\": \"Label\"}");
                } else if (value.has("row")) {
                    if (!value.get("row").isInt() || value.get("row").asInt() < 1 || value.get("row").asInt() > 100) {
                        errors.add(at + ".click.row: a whole number from 1 to 100");
                    }
                } else {
                    label(value.get("button"), at + ".click.button", errors);
                }
                if (step.has("optional") && !step.get("optional").isBoolean()) {
                    errors.add(at + ".optional: true or false");
                }
            }
            default -> expect(value, at + ".expect", errors);
        }
    }

    private static void expect(JsonNode value, String at, List<String> errors) {
        if (value == null || !value.isObject() || value.size() != 1) {
            errors.add(at + ": exactly one of visible, notVisible, rows, column, available");
            return;
        }
        String key = value.fieldNames().next();
        JsonNode what = value.get(key);
        if (!EXPECTS.contains(key)) {
            errors.add(at + "." + key + ": unknown, use visible, notVisible, rows, column or available");
            return;
        }
        switch (key) {
            case "visible", "notVisible", "column" -> label(what, at + "." + key, errors);
            case "available" -> {
                if (!what.isBoolean()) {
                    errors.add(at + ".available: true (the page was available for the role) or false");
                }
            }
            default -> {
                if (!what.isObject() || what.isEmpty()) {
                    errors.add(at + ".rows: {\"min\": 1} and/or {\"max\": 10}");
                    return;
                }
                for (Iterator<String> keys = what.fieldNames(); keys.hasNext();) {
                    String limit = keys.next();
                    if (!limit.equals("min") && !limit.equals("max")) {
                        errors.add(at + ".rows." + limit + ": unknown key (min, max)");
                    } else if (!what.get(limit).isInt() || what.get(limit).asInt() < 0 || what.get(limit).asInt() > 100000) {
                        errors.add(at + ".rows." + limit + ": a whole number, 0 or more");
                    }
                }
                if (what.has("min") && what.has("max") && what.get("min").asInt() > what.get("max").asInt()) {
                    errors.add(at + ".rows: min is more than max");
                }
            }
        }
    }

    private static void label(JsonNode value, String at, List<String> errors) {
        if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().length() > MAX_TEXT
                || CONTROL.matcher(value.asText()).find()) {
            errors.add(at + ": text of 1 to " + MAX_TEXT + " characters");
        }
    }

    private static Map<String, String> params(JsonNode node, String at, List<String> errors) {
        Map<String, String> params = new LinkedHashMap<>();
        if (node == null || node.isNull()) {
            return params;
        }
        if (!node.isObject() || node.size() > 10) {
            errors.add(at + ": an object of up to 10 values, such as {\"id\": \"5\"}");
            return params;
        }
        for (Iterator<Map.Entry<String, JsonNode>> each = node.fields(); each.hasNext();) {
            Map.Entry<String, JsonNode> entry = each.next();
            JsonNode value = entry.getValue();
            if (!PARAM.matcher(entry.getKey()).matches() || entry.getKey().equals("draft")) {
                errors.add(at + "." + entry.getKey() + ": not a parameter name");
            } else if (!(value.isTextual() || value.isInt()) || value.asText().length() > MAX_TEXT
                    || CONTROL.matcher(value.asText()).find()) {
                errors.add(at + "." + entry.getKey() + ": text or a whole number, up to " + MAX_TEXT + " characters");
            } else {
                params.put(entry.getKey(), value.asText());
            }
        }
        return params;
    }

    private static String text(JsonNode root, String key, boolean required, List<String> errors, int max) {
        JsonNode value = root.get(key);
        if (value == null || value.isNull()) {
            if (required) {
                errors.add(key + ": required");
            }
            return null;
        }
        if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > max) {
            errors.add(key + ": text of 1 to " + max + " characters");
            return null;
        }
        return value.asText();
    }
}
