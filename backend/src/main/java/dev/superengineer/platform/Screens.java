package dev.superengineer.platform;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads declarative pages and React project manifests. An unknown key, kind, format or field type is an error that
 * names the key. The reader validates the format; the APIs and the opened
 * screens exist is checked by {@link ScreenController}, which knows the services and the screens.
 */
final class Screens {

    static final int MAX_SIZE = 64 * 1024;
    static final int MAX_TEXT = 200;
    static final int MAX_TITLE = 80;
    static final int MAX_LABEL = 60;

    static final Set<String> KINDS = Set.of("table", "form", "detail", "react");
    /** How a value is shown. The renderer's look stays the same because this list is fixed. */
    static final Set<String> FORMATS = Set.of("text", "number", "date", "datetime", "money", "tag", "boolean");
    static final Set<String> FIELD_TYPES = Set.of("text", "textarea", "number", "date", "select", "checkbox");
    static final Set<String> FILTER_TYPES = Set.of("select", "text");
    static final Set<String> STYLES = Set.of("primary", "secondary", "danger");

    /** {@code METHOD /api/s/<service>/<path>}, with {name} for a value of the screen's address. */
    static final Pattern API = Pattern.compile(
            "(GET|POST|PUT|PATCH|DELETE) /api/s/([a-z][a-z0-9]{1,29})((?:/(?:[A-Za-z0-9._~-]+|\\{[a-z][A-Za-z0-9]*\\}))*)");
    static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{1,49}");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,39}(\\.[A-Za-z][A-Za-z0-9_]{0,39}){0,4}");
    private static final Pattern PARAM = Pattern.compile("[a-z][A-Za-z0-9]{0,29}");
    private static final Pattern FORBIDDEN = Pattern.compile("[<>]|://|(?i:javascript:|data:)|\\p{Cntrl}");

    private static final ObjectMapper JSON = JsonMapper.builder().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build();

    /** An API a screen calls: the method and the address, with {name} left as written. */
    record Api(String method, String service, String path, String text) {}

    /**
     * What the reader found. {@code errors} is empty for a good page. {@code definition} is the page in its stored
     * form (the same data, indented and in the order written).
     */
    record Page(List<String> errors, String definition, List<Api> apis, List<String> opens, String kind, String title) {}

    private Screens() {}

    /** The canonical text of a page, as it is stored and written to Git. */
    static String text(JsonNode node) {
        try {
            return JSON.writerWithDefaultPrettyPrinter().writeValueAsString(node) + "\n";
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Any value as compact JSON text. */
    static String compact(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static JsonNode tree(String definition) {
        try {
            return JSON.readTree(definition);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("a stored page is not JSON", e);
        }
    }

    /** Reads a page given as JSON text. */
    static Page read(String definition) {
        if (definition == null || definition.isBlank()) {
            return failed("definition is required: the page as a JSON object");
        }
        if (definition.length() > ScreenProject.MAX_SIZE) {
            return failed("the project exceeds " + ScreenProject.MAX_SIZE + " characters");
        }
        try {
            return read(JSON.readTree(definition));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return failed("not valid JSON: " + e.getOriginalMessage());
        }
    }

    /** Reads a page given as a tree. */
    static Page read(JsonNode root) {
        Reader reader = new Reader();
        reader.page(root);
        String text = root != null && root.isObject() ? text(root) : null;
        if (text != null && ScreenProject.custom(root)
                && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > ScreenProject.MAX_SIZE) {
            reader.errors.add("the project exceeds " + ScreenProject.MAX_SIZE + " bytes");
        } else if (text != null && !ScreenProject.custom(root) && text.length() > MAX_SIZE) {
            reader.errors.add("the page is " + text.length() + " characters; the limit is " + MAX_SIZE);
        }
        return new Page(List.copyOf(reader.errors), text, List.copyOf(reader.apis), List.copyOf(reader.opens),
                reader.kind, reader.title);
    }

    private static Page failed(String error) {
        return new Page(List.of(error), null, List.of(), List.of(), null, null);
    }

    /** The values of {name} in an API address, in the order they appear. */
    static List<String> placeholders(String address) {
        List<String> names = new ArrayList<>();
        var matcher = Pattern.compile("\\{([a-z][A-Za-z0-9]*)}").matcher(address);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** The reading itself: one pass, collecting every error. */
    private static final class Reader {
        final List<String> errors = new ArrayList<>();
        final List<Api> apis = new ArrayList<>();
        final Set<String> opens = new LinkedHashSet<>();
        String kind;
        String title;

        void page(JsonNode root) {
            if (root == null || !root.isObject()) {
                errors.add("the page must be a JSON object");
                return;
            }
            kind = text(root, "kind", "kind", true, 20);
            if (kind != null && !KINDS.contains(kind)) {
                errors.add("kind: '" + kind + "' is not one of table, form, detail, react");
                kind = null;
            }
            title = text(root, "title", "title", true, MAX_TITLE);
            if (kind == null) {
                strings(root, "$");
                return;
            }
            switch (kind) {
                case "react" -> {
                    keys(root, "$", "kind", "title", "apis", "opens", "params", "files");
                    JsonNode routes = array(root, "apis", "apis", false, 100);
                    for (int i = 0; routes != null && i < routes.size(); i++) {
                        api(JSON.createObjectNode().set("api", routes.get(i)), "api", "apis[" + i + "]",
                                "GET", "POST", "PUT", "PATCH", "DELETE");
                    }
                    JsonNode links = array(root, "opens", "opens", false, 100);
                    for (int i = 0; links != null && i < links.size(); i++) {
                        screen(JSON.createObjectNode().set("open", links.get(i)), "opens[" + i + "]");
                    }
                    JsonNode params = array(root, "params", "params", false, 20);
                    for (int i = 0; params != null && i < params.size(); i++) {
                        if (!params.get(i).isTextual() || !PARAM.matcher(params.get(i).asText()).matches()
                                || params.get(i).asText().equals("draft")) {
                            errors.add("params[" + i + "]: use a parameter name such as id");
                        }
                    }
                    ScreenProject.validate(root.get("files"), errors);
                    strings(ScreenProject.manifest(root), "$");
                    return;
                }
                case "table" -> {
                    keys(root, "$", "kind", "title", "source", "columns", "filters", "rowAction", "actions", "pageSize");
                    source(root, "source", true, "GET");
                    columns(root);
                    filters(root);
                    open(root.get("rowAction"), "rowAction");
                    actions(root, "actions", false);
                    if (root.has("pageSize")) {
                        JsonNode size = root.get("pageSize");
                        if (!size.isInt() || size.asInt() < 5 || size.asInt() > 100) {
                            errors.add("pageSize: a whole number from 5 to 100");
                        }
                    }
                }
                case "form" -> {
                    keys(root, "$", "kind", "title", "load", "fields", "submit");
                    source(root, "load", false, "GET");
                    inputs(root);
                    submit(root);
                }
                default -> {
                    keys(root, "$", "kind", "title", "source", "fields", "actions");
                    source(root, "source", true, "GET");
                    shown(root);
                    actions(root, "actions", false);
                }
            }
            strings(root, "$");
        }

        /** Unknown keys are refused. */
        void keys(JsonNode node, String where, String... allowed) {
            Set<String> known = Set.of(allowed);
            for (Iterator<String> names = node.fieldNames(); names.hasNext();) {
                String name = names.next();
                if (!known.contains(name)) {
                    errors.add((where.equals("$") ? "" : where + ".") + name + ": unknown key (known: "
                            + String.join(", ", allowed) + ")");
                }
            }
        }

        /** Every text in the page: no HTML, no script, no address outside the box. */
        void strings(JsonNode node, String where) {
            if (node.isTextual()) {
                String value = node.asText();
                if (value.length() > MAX_TEXT) {
                    errors.add(where + ": text is up to " + MAX_TEXT + " characters");
                } else if (FORBIDDEN.matcher(value).find()) {
                    errors.add(where + ": no HTML, script, control characters or addresses outside the box in text");
                }
            } else if (node.isObject()) {
                node.fields().forEachRemaining(entry -> strings(entry.getValue(),
                        where.equals("$") ? entry.getKey() : where + "." + entry.getKey()));
            } else if (node.isArray()) {
                for (int i = 0; i < node.size(); i++) {
                    strings(node.get(i), where + "[" + i + "]");
                }
            }
        }

        /** A text value of an object; null (and an error if required) when missing or not text. */
        String text(JsonNode node, String key, String where, boolean required, int max) {
            JsonNode value = node.get(key);
            if (value == null || value.isNull()) {
                if (required) {
                    errors.add(where + ": required");
                }
                return null;
            }
            if (!value.isTextual() || value.asText().isBlank()) {
                errors.add(where + ": must be text");
                return null;
            }
            if (value.asText().length() > max) {
                errors.add(where + ": up to " + max + " characters");
                return null;
            }
            return value.asText();
        }

        JsonNode object(JsonNode parent, String key, String where, boolean required) {
            JsonNode value = parent.get(key);
            if (value == null || value.isNull()) {
                if (required) {
                    errors.add(where + ": required");
                }
                return null;
            }
            if (!value.isObject()) {
                errors.add(where + ": must be an object");
                return null;
            }
            return value;
        }

        JsonNode array(JsonNode parent, String key, String where, boolean required, int max) {
            JsonNode value = parent.get(key);
            if (value == null || value.isNull()) {
                if (required) {
                    errors.add(where + ": required");
                }
                return null;
            }
            if (!value.isArray() || value.isEmpty() || value.size() > max) {
                errors.add(where + ": a list of 1 to " + max);
                return null;
            }
            return value;
        }

        /** {@code {"api": "METHOD /api/s/..."}}; the method must be one of {@code methods}. */
        void source(JsonNode parent, String key, boolean required, String... methods) {
            JsonNode node = object(parent, key, key, required);
            if (node != null) {
                keys(node, key, "api");
                api(node, "api", key + ".api", methods);
            }
        }

        void api(JsonNode node, String key, String where, String... methods) {
            String address = text(node, key, where, true, 200);
            if (address == null) {
                return;
            }
            var matcher = API.matcher(address);
            if (!matcher.matches()) {
                errors.add(where + ": '" + address + "' is not METHOD /api/s/<service>/<path>");
                return;
            }
            if (!List.of(methods).contains(matcher.group(1))) {
                errors.add(where + ": the method is " + String.join(" or ", methods) + " here, not " + matcher.group(1));
                return;
            }
            apis.add(new Api(matcher.group(1), matcher.group(2), matcher.group(3), address));
        }

        String format(JsonNode node, String where) {
            String format = text(node, "format", where + ".format", false, 20);
            if (format != null && !FORMATS.contains(format)) {
                errors.add(where + ".format: '" + format + "' is not one of " + String.join(", ", sorted(FORMATS)));
            }
            return format;
        }

        String field(JsonNode node, String key, String where) {
            String field = text(node, key, where + "." + key, true, 200);
            if (field != null && !FIELD.matcher(field).matches()) {
                errors.add(where + "." + key + ": '" + field + "' is not a field name (letters, digits, _ and .)");
            }
            return field;
        }

        void columns(JsonNode root) {
            JsonNode columns = array(root, "columns", "columns", true, 30);
            for (int i = 0; columns != null && i < columns.size(); i++) {
                String where = "columns[" + i + "]";
                JsonNode column = columns.get(i);
                if (!column.isObject()) {
                    errors.add(where + ": must be an object");
                    continue;
                }
                keys(column, where, "field", "title", "format");
                field(column, "field", where);
                text(column, "title", where + ".title", true, MAX_LABEL);
                format(column, where);
            }
        }

        void filters(JsonNode root) {
            JsonNode filters = array(root, "filters", "filters", false, 10);
            for (int i = 0; filters != null && i < filters.size(); i++) {
                String where = "filters[" + i + "]";
                JsonNode filter = filters.get(i);
                if (!filter.isObject()) {
                    errors.add(where + ": must be an object");
                    continue;
                }
                keys(filter, where, "field", "title", "type", "options");
                String field = field(filter, "field", where);
                if (field != null && field.contains(".")) {
                    errors.add(where + ".field: a filter is sent as a query parameter, so no dots");
                }
                text(filter, "title", where + ".title", false, MAX_LABEL);
                String type = text(filter, "type", where + ".type", true, 20);
                if (type != null && !FILTER_TYPES.contains(type)) {
                    errors.add(where + ".type: '" + type + "' is not one of select, text");
                }
                options(filter, where, "select".equals(type));
            }
        }

        void options(JsonNode node, String where, boolean required) {
            JsonNode options = array(node, "options", where + ".options", required, 50);
            for (int i = 0; options != null && i < options.size(); i++) {
                if (!options.get(i).isTextual() || options.get(i).asText().isBlank() || options.get(i).asText().length() > MAX_LABEL) {
                    errors.add(where + ".options[" + i + "]: text up to " + MAX_LABEL + " characters");
                }
            }
            if (!required && node.has("options")) {
                errors.add(where + ".options: only for a select");
            }
        }

        /** {@code {"open": "<screen>", "param": "id"}}: the row's field {@code param} is passed to the screen as {@code param}. */
        void open(JsonNode node, String where) {
            if (node == null || node.isNull()) {
                return;
            }
            if (!node.isObject()) {
                errors.add(where + ": must be an object");
                return;
            }
            keys(node, where, "open", "param");
            String param = text(node, "param", where + ".param", false, 30);
            if (param != null && !PARAM.matcher(param).matches()) {
                errors.add(where + ".param: a name like id");
            }
            screen(node, where + ".open");
        }

        void screen(JsonNode node, String where) {
            String name = text(node, "open", where, true, 50);
            if (name == null) {
                return;
            }
            if (!NAME.matcher(name).matches()) {
                errors.add(where + ": '" + name + "' is not a screen name (lower case letters, digits, hyphens)");
            } else {
                opens.add(name);
            }
        }

        /** Buttons that open a screen (table) or call an API (detail). */
        void actions(JsonNode root, String key, boolean required) {
            JsonNode actions = array(root, key, key, required, 8);
            boolean table = "table".equals(kind);
            for (int i = 0; actions != null && i < actions.size(); i++) {
                String where = key + "[" + i + "]";
                JsonNode action = actions.get(i);
                if (!action.isObject()) {
                    errors.add(where + ": must be an object");
                    continue;
                }
                if (table) {
                    keys(action, where, "label", "open");
                    text(action, "label", where + ".label", true, MAX_LABEL);
                    screen(action, where + ".open");
                    continue;
                }
                keys(action, where, "label", "api", "confirm", "open", "style");
                text(action, "label", where + ".label", true, MAX_LABEL);
                text(action, "confirm", where + ".confirm", false, MAX_TEXT);
                String style = text(action, "style", where + ".style", false, 20);
                if (style != null && !STYLES.contains(style)) {
                    errors.add(where + ".style: '" + style + "' is not one of primary, secondary, danger");
                }
                if (!action.has("api") && !action.has("open")) {
                    errors.add(where + ": needs an api to call, an open, or both");
                }
                if (action.has("api")) {
                    api(action, "api", where + ".api", "POST", "PUT", "PATCH", "DELETE");
                }
                if (action.has("open")) {
                    screen(action, where + ".open");
                }
            }
        }

        /** The fields a detail shows. */
        void shown(JsonNode root) {
            JsonNode fields = array(root, "fields", "fields", true, 40);
            for (int i = 0; fields != null && i < fields.size(); i++) {
                String where = "fields[" + i + "]";
                JsonNode field = fields.get(i);
                if (!field.isObject()) {
                    errors.add(where + ": must be an object");
                    continue;
                }
                keys(field, where, "field", "title", "format");
                field(field, "field", where);
                text(field, "title", where + ".title", true, MAX_LABEL);
                format(field, where);
            }
        }

        /** The fields a form asks for. */
        void inputs(JsonNode root) {
            JsonNode fields = array(root, "fields", "fields", true, 40);
            Set<String> names = new LinkedHashSet<>();
            for (int i = 0; fields != null && i < fields.size(); i++) {
                String where = "fields[" + i + "]";
                JsonNode field = fields.get(i);
                if (!field.isObject()) {
                    errors.add(where + ": must be an object");
                    continue;
                }
                keys(field, where, "name", "label", "type", "required", "options", "help", "max");
                String name = text(field, "name", where + ".name", true, 40);
                if (name != null && !FIELD.matcher(name).matches() || name != null && name.contains(".")) {
                    errors.add(where + ".name: '" + name + "' is not a field name (letters, digits and _)");
                } else if (name != null && !names.add(name)) {
                    errors.add(where + ".name: '" + name + "' is used twice");
                }
                text(field, "label", where + ".label", true, MAX_LABEL);
                text(field, "help", where + ".help", false, MAX_TEXT);
                String type = text(field, "type", where + ".type", true, 20);
                if (type != null && !FIELD_TYPES.contains(type)) {
                    errors.add(where + ".type: '" + type + "' is not one of " + String.join(", ", sorted(FIELD_TYPES)));
                }
                if (field.has("required") && !field.get("required").isBoolean()) {
                    errors.add(where + ".required: true or false");
                }
                if (field.has("max") && (!field.get("max").isInt() || field.get("max").asInt() < 1
                        || field.get("max").asInt() > 100_000)) {
                    errors.add(where + ".max: a whole number from 1 to 100000");
                }
                options(field, where, "select".equals(type));
            }
        }

        void submit(JsonNode root) {
            JsonNode submit = object(root, "submit", "submit", true);
            if (submit == null) {
                return;
            }
            keys(submit, "submit", "api", "label", "open");
            api(submit, "api", "submit.api", "POST", "PUT", "PATCH");
            text(submit, "label", "submit.label", false, MAX_LABEL);
            if (submit.has("open")) {
                screen(submit, "submit.open");
            }
        }

        static List<String> sorted(Set<String> values) {
            return values.stream().sorted().toList();
        }
    }

    /** A screen's definition as a map, for answers. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> map(String definition) {
        try {
            return JSON.readValue(definition, Map.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("a stored page is not JSON", e);
        }
    }
}
