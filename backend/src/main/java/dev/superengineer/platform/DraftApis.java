package dev.superengineer.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The APIs a service's draft offers, read from its source without compiling it: the mapping annotations of its
 * controllers. A best effort for screens (docs/screens-design.md): the running service lists its own APIs exactly, a
 * draft only has its text. An address built in code instead of written in the annotation is not found.
 */
final class DraftApis {

    private static final Pattern TYPE = Pattern.compile("\\b(class|interface|record|enum)\\s+[A-Za-z_]");
    private static final Pattern REQUEST = Pattern.compile("@RequestMapping\\s*(\\(([^)]*)\\))?");
    private static final Pattern SHORT = Pattern.compile("@(Get|Post|Put|Patch|Delete)Mapping\\s*(\\(([^)]*)\\))?");
    private static final Pattern LITERAL = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern METHOD = Pattern.compile("RequestMethod\\.([A-Z]+)");

    private DraftApis() {}

    /** Lines like {@code GET /api/s/journal/entries/{id}}, for the Java files of a draft. */
    static List<String> of(String service, Map<String, String> files) {
        List<String> apis = new ArrayList<>();
        files.forEach((path, source) -> {
            if (path.endsWith(".java") && !path.endsWith("Test.java")) {
                apis.addAll(scan(service, source));
            }
        });
        return apis;
    }

    private static List<String> scan(String service, String source) {
        String clean = source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
        Matcher type = TYPE.matcher(clean);
        if (!type.find()) {
            return List.of();
        }
        String head = clean.substring(0, type.start());
        String body = clean.substring(type.start());
        String base = "";
        Matcher request = REQUEST.matcher(head);
        if (request.find() && request.group(2) != null) {
            base = first(request.group(2));
        }
        List<String> found = new ArrayList<>();
        Matcher mapping = SHORT.matcher(body);
        while (mapping.find()) {
            found.add(mapping.group(1).toUpperCase() + " " + join(service, base,
                    mapping.group(3) == null ? "" : first(mapping.group(3))));
        }
        Matcher own = REQUEST.matcher(body);
        while (own.find()) {
            String arguments = own.group(2) == null ? "" : own.group(2);
            Matcher method = METHOD.matcher(arguments);
            found.add((method.find() ? method.group(1) : "ANY") + " " + join(service, base, first(arguments)));
        }
        return found;
    }

    private static String first(String arguments) {
        Matcher literal = LITERAL.matcher(arguments);
        return literal.find() ? literal.group(1) : "";
    }

    private static String join(String service, String base, String path) {
        return ("/api/s/" + service + "/" + base + "/" + path).replaceAll("/+", "/").replaceAll("(?<=.)/$", "");
    }
}
