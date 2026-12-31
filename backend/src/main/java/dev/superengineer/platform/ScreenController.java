package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages versioned declarative pages and compiled React screens. The live endpoint reads a published version
 * for a signed-in user; the
 * rest is the platform API, which needs no sign-in. Hiding a screen protects nothing: the services check the roles.
 */
@RestController
@RequestMapping("/api/screens")
class ScreenController {

    record Draft(JsonNode definition, String reason) {}

    record ProjectFile(String path, String content, JsonNode files, String reason) {}

    record Deployment(String note, List<String> requirements, Boolean skipTests, String skipTestsReason,
            Boolean dryRun, Integer fromVersion) {}

    record Removal(String reason) {}

    record Preview(String version, String role, Map<String, String> params) {}

    record Empty() {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ChangeLog changes;
    private final Implementations implementations;
    private final ServiceHost services;
    private final Sessions sessions;
    private final MenuController menus;
    private final GitCopy git;
    private final Browser browser;
    private final ScreenTester tester;
    private final ScreenProject projects;
    private record Candidate(String definition, String bundle) {}

    private final Map<String, Candidate> candidates = new ConcurrentHashMap<>();

    ScreenController(JdbcTemplate jdbc, PlatformTransactionManager transactions, ChangeLog changes,
            Implementations implementations, ServiceHost services, Sessions sessions, MenuController menus,
            GitCopy git, Browser browser, ScreenTester tester, ScreenProject projects) {
        this.browser = browser;
        this.tester = tester;
        this.projects = projects;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.changes = changes;
        this.implementations = implementations;
        this.services = services;
        this.sessions = sessions;
        this.menus = menus;
        this.git = git;
    }

    @GetMapping
    List<Map<String, Object>> list() {
        List<Map<String, Object>> screens = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("select name, definition, scenarios::text as scenarios, live_version "
                + "from adm_screen order by name")) {
            String name = (String) row.get("name");
            Integer live = (Integer) row.get("live_version");
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("name", name);
            Screens.Page page = Screens.read((String) row.get("definition"));
            answer.put("kind", page.kind());
            answer.put("title", page.title());
            answer.put("liveVersion", live);
            answer.put("scenarios", tester.stored((String) row.get("scenarios")).size());
            answer.put("draftDiffers", live == null || !row.get("definition").equals(version(name, live).get("definition"))
                    || !row.get("scenarios").equals(version(name, live).get("scenarios")));
            answer.put("requirements", live == null ? List.of() : codes(name, live));
            answer.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
            answer.put("menuEntries", jdbc.queryForList("select code from adm_menu where screen = ? order by code",
                    String.class, name));
            screens.add(answer);
        }
        return screens;
    }

    /**
     * The draft's page, or a deployed version's, with the versions. With {@code files=false} or a {@code path} a
     * React project's file contents are left out: their sizes are listed, and the file of {@code path} is given apart.
     */
    @GetMapping("/{name}")
    Map<String, Object> get(@PathVariable String name, @RequestParam(required = false) Integer version,
            @RequestParam(required = false) String path, @RequestParam(required = false) Boolean files) {
        Map<String, Object> screen = screen(name);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("liveVersion", screen.get("live_version"));
        answer.put("versions", jdbc.queryForList("""
                select version, note, requirements, tests_skipped_reason as "testsSkippedReason",
                       gate_run_id as "gateRunId", created_at::text as created_at from adm_screen_version where screen = ? order by version""", name)
                .stream().map(row -> {
                    Map<String, Object> each = new LinkedHashMap<>(row);
                    each.put("requirements", Screens.tree(String.valueOf(each.get("requirements"))));
                    return each;
                }).toList());
        answer.put("definitionOf", version == null ? "draft" : "version " + version);
        String definition = version == null ? (String) screen.get("definition")
                : (String) version(name, version).get("definition");
        if (path == null && !Boolean.FALSE.equals(files)) {
            answer.put("definition", Screens.map(definition));
        } else {
            leaveOutFiles(answer, Screens.tree(definition), path);
        }
        Map<String, Object> scenarios = new LinkedHashMap<>();
        tester.stored(version == null ? (String) screen.get("scenarios") : (String) version(name, version).get("scenarios"))
                .forEach((test, text) -> scenarios.put(test, Screens.map(text)));
        answer.put("scenarios", scenarios);
        return answer;
    }

    private static void leaveOutFiles(Map<String, Object> answer, JsonNode definition, String path) {
        if (!ScreenProject.custom(definition)) {
            if (path != null) throw bad("path: this screen is not a React project");
            answer.put("definition", Screens.map(Screens.text(definition)));
            return;
        }
        answer.put("definition", Screens.map(Screens.text(ScreenProject.manifest(definition))));
        JsonNode files = definition.path("files");
        Map<String, Object> sizes = new LinkedHashMap<>();
        files.fields().forEachRemaining(file -> sizes.put(file.getKey(), file.getValue().asText().length()));
        answer.put("fileNames", sizes);
        if (path != null) {
            if (!files.has(path)) throw notFound("no file '" + path + "' in this screen");
            answer.put("file", Map.of("path", path, "content", files.get(path).asText()));
        }
    }

    /**
     * Creates the screen or replaces its draft. The format is checked; a mistake stores nothing. A React definition
     * without {@code files} takes those of the React draft it replaces.
     */
    @PutMapping(path = "/{name}/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> save(@PathVariable String name, @RequestBody Draft request) {
        if (!Screens.NAME.matcher(name).matches()) {
            throw bad("name is 2 to 50 lower case letters, digits and hyphens, starting with a letter");
        }
        // /api/screens/live/... and /draft/... are the public addresses that read a screen (box/nginx.conf).
        if (name.equals("live") || name.equals("draft")) {
            throw bad("a screen cannot be called 'live' or 'draft'");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            throw bad("reason is required");
        }
        Screens.Page page = read(withDraftFiles(name, request.definition()));
        if (!page.errors().isEmpty()) {
            throw bad("nothing was saved: " + String.join("; ", page.errors()));
        }
        boolean created = jdbc.queryForList("select 1 from adm_screen where name = ?", name).isEmpty();
        transaction.executeWithoutResult(status -> {
            changes.reason(request.reason());
            if (created) {
                jdbc.update("insert into adm_screen (name, definition) values (?, ?)", name, page.definition());
            } else {
                jdbc.update("update adm_screen set definition = ?, updated_at = now() where name = ?",
                        page.definition(), name);
            }
        });
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("change", created ? "created" : "updated");
        answer.put("kind", page.kind());
        answer.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
        answer.put("opens", page.opens());
        return answer;
    }

    private JsonNode withDraftFiles(String name, JsonNode definition) {
        if (definition == null) return null;
        JsonNode sent = definition;
        if (definition.isTextual()) {
            try {
                sent = Screens.tree(definition.asText());
            } catch (IllegalStateException e) {
                return definition; // not JSON: the reader says so
            }
        }
        if (!ScreenProject.custom(sent) || sent.has("files")) return definition;
        JsonNode draft = jdbc.queryForList("select definition from adm_screen where name = ?", String.class, name)
                .stream().findFirst().map(Screens::tree).orElse(null);
        if (!ScreenProject.custom(draft)) return definition;
        ObjectNode merged = ((ObjectNode) sent).deepCopy();
        merged.set("files", draft.get("files"));
        return merged;
    }

    /** Changes one file ({@code path}) or several ({@code files}, null removes) of a React draft, all or none. */
    @PutMapping(path = "/{name}/files", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> saveFile(@PathVariable String name, @RequestBody ProjectFile request) {
        JsonNode saved = Screens.tree((String) screen(name).get("definition"));
        if (!ScreenProject.custom(saved)) throw bad("this screen is not a React project");
        boolean several = request.files() != null && !request.files().isNull();
        boolean one = request.path() != null && !request.path().isBlank();
        if (several == one || (several && request.content() != null)) {
            throw bad("give path (with or without content), or files");
        }
        ObjectNode definition = ((ObjectNode) saved).deepCopy();
        ObjectNode files = (ObjectNode) definition.path("files");
        if (several) {
            if (!request.files().isObject() || request.files().isEmpty()) {
                throw bad("files is an object of path to content, null to remove");
            }
            request.files().fields().forEachRemaining(file -> {
                if (file.getValue().isNull()) files.remove(file.getKey());
                else files.set(file.getKey(), file.getValue());
            });
        } else if (request.content() == null) {
            files.remove(request.path());
        } else {
            files.put(request.path(), request.content());
        }
        return save(name, new Draft(definition, request.reason()));
    }

    /** Checks references and attempts a build for a React project. */
    @PostMapping(path = "/{name}/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> check(@PathVariable String name, @RequestBody(required = false) Empty ignored) {
        Map<String, Object> screen = screen(name);
        Screens.Page page = Screens.read((String) screen.get("definition"));
        List<String> problems = new ArrayList<>(page.errors());
        if (page.errors().isEmpty()) {
            problems.addAll(missing(page));
            checkBuild(page, problems);
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("ok", problems.isEmpty());
        answer.put("errors", problems);
        answer.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
        answer.put("opens", page.opens());
        return answer;
    }

    /**
     * Saves the draft as the next version and shows it at once. Names requirement codes. Unless skipped (skip_tests with
     * a reason), a real deploy first runs all of the draft's scenarios in the browser add-on, and any failure, error,
     * blocked step, skip or time out refuses it with nothing changed (ScreenTester.gate, the same rule as services).
     * A dry run checks the build and counts scenarios.
     */
    @PostMapping(path = "/{name}/deploy", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized ResponseEntity<Map<String, Object>> deploy(@PathVariable String name, @RequestBody Deployment request) {
        boolean dryRun = Boolean.TRUE.equals(request.dryRun());
        Map<String, Object> draft = screen(name);
        boolean skip = Boolean.TRUE.equals(request.skipTests());
        if (skip && (request.skipTestsReason() == null || request.skipTestsReason().isBlank())) {
            throw bad("skip_tests needs skip_tests_reason: say why the tests are not run. It is kept with the version");
        }
        Integer from = request.fromVersion();
        Map<String, Object> source = from == null ? draft : version(name, from);
        String definition = (String) source.get("definition");
        String scenarios = (String) source.get("scenarios");
        int version = jdbc.queryForObject(
                "select coalesce(max(version), 0) + 1 from adm_screen_version where screen = ?", Integer.class, name);
        Screens.Page page = Screens.read(definition);
        List<String> problems = new ArrayList<>(page.errors());
        if (page.errors().isEmpty()) {
            problems.addAll(missing(page));
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        String storedBundle = from == null ? null : bundle(name, from);
        boolean buildBundle = "react".equals(page.kind()) && (storedBundle == null
                || !"inline".equals(Screens.tree(storedBundle).path("runtime").asText()));
        if (dryRun) {
            if (buildBundle && page.errors().isEmpty()) checkBuild(page, problems);
            int count = tester.read(scenarios).size();
            List<String> warnings = new ArrayList<>();
            if (skip) {
                warnings.add("skip_tests would be recorded with the version: " + request.skipTestsReason().strip());
            } else if (count == 0) {
                warnings.add("screen '" + name + "' has no scenarios, so nothing would check this version in a browser");
            } else if (!browser.on()) {
                warnings.add(count + " scenario" + (count == 1 ? "" : "s") + " would have to run and " + Browser.OFF
                        + ": a real deploy would be refused unless skip_tests with skip_tests_reason is given");
            }
            answer.put("dryRun", true);
            answer.put("ok", problems.isEmpty());
            answer.put("problems", problems);
            answer.put("nextVersion", version);
            answer.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
            answer.put("opens", page.opens());
            answer.put("tests", Map.of("wouldRun", skip ? 0 : count, "scenarios", count, "browser", browser.status(),
                    "ran", false));
            answer.put("warnings", warnings);
            return ResponseEntity.ok(answer);
        }
        if (request.note() == null || request.note().isBlank()) {
            throw bad("note is required: say what changed and why");
        }
        if (request.requirements() == null || request.requirements().isEmpty()) {
            List<String> before = implementations.codes("screen", name, version - 1);
            if (!before.isEmpty()) {
                throw bad("requirements is required: all the codes this version implements. Version " + (version - 1)
                        + " had " + String.join(", ", before));
            }
        }
        var targets = implementations.targets(request.requirements());
        if (!problems.isEmpty()) {
            throw bad("nothing was changed: " + String.join("; ", problems));
        }
        String bundle = buildBundle ? build(page) : storedBundle;
        String hash = hash(definition, scenarios, bundle);
        // The last thing before the switch: all of the draft's scenarios, in the browser add-on. A failure refuses.
        Map<String, Object> tests = withCandidate(name, definition, bundle,
                () -> tester.gate(name, scenarios, hash, skip, request.skipTestsReason()));
        Long gateRun = (Long) tests.get("runId");
        String skipped = skip ? request.skipTestsReason().strip() : null;
        String codes = Screens.compact(targets.stream().map(Implementations.Target::code).toList());
        transaction.executeWithoutResult(status -> {
            changes.reason(request.note());
            jdbc.update("""
                    insert into adm_screen_version (screen, version, definition, scenarios, note, requirements,
                                                    gate_run_id, tests_skipped_reason, files_hash, bundle)
                    values (?, ?, ?, ?::jsonb, ?, ?::jsonb, ?, ?, ?, ?)""",
                    name, version, definition, scenarios, request.note(), codes, gateRun, skipped, hash, bundle);
            jdbc.update("update adm_screen set live_version = ? where name = ?", version, name);
            implementations.record(targets, "screen", name, version, request.note());
        });
        git.update();
        answer.put("name", name);
        answer.put("version", version);
        answer.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
        answer.put("opens", page.opens());
        answer.put("tests", tests);
        if (tests.get("warning") != null) {
            answer.put("warnings", List.of(tests.get("warning")));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(answer);
    }

    /** Takes the screen off the menu's pages, keeping its versions and draft. One never deployed is deleted. */
    @PostMapping(path = "/{name}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> remove(@PathVariable String name, @RequestBody Removal request) {
        Map<String, Object> screen = screen(name);
        if (request.reason() == null || request.reason().isBlank()) {
            throw bad("reason is required");
        }
        List<String> entries = jdbc.queryForList("select code from adm_menu where screen = ? order by code",
                String.class, name);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        if (screen.get("live_version") == null) {
            if (!jdbc.queryForList("select 1 from adm_screen_version where screen = ?", name).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "screen '" + name + "' is not live");
            }
            transaction.executeWithoutResult(status -> {
                changes.reason(request.reason());
                jdbc.update("delete from adm_screen where name = ?", name);
            });
            answer.put("result", "deleted; it had never been deployed");
        } else {
            transaction.executeWithoutResult(status -> {
                changes.reason(request.reason());
                jdbc.update("update adm_screen set live_version = null where name = ?", name);
            });
            git.update();
            answer.put("result", "removed; its versions and draft are kept");
        }
        if (!entries.isEmpty()) {
            answer.put("warnings", List.of("menu entries still name this screen and now open the placeholder: "
                    + String.join(", ", entries)));
        }
        return answer;
    }

    /**
     * The live page for the renderer. A signed-in user gets it if one of their roles sees a menu entry that names the
     * screen, or if a screen they may see opens it (so a detail page needs no menu entry of its own). ADMIN gets any.
     * A convenience, not security: the services check the roles on every call.
     */
    @GetMapping("/live/{name}")
    Map<String, Object> live(@PathVariable String name, HttpServletRequest request) {
        Sessions.Session session = sessions.find(request)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "sign in first"));
        if (session.mustChangePassword()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "change your temporary password first");
        }
        Integer version = (Integer) screen(name).get("live_version");
        if (version == null) {
            throw notFound("no such screen");
        }
        if (!session.roles().contains("ADMIN") && !reachable(session.roles()).contains(name)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "your roles do not include this screen");
        }
        Map<String, Object> deployed = version(name, version);
        return runtime(name, version, (String) deployed.get("definition"), bundle(name, version));
    }

    /**
     * The draft page, for a test sign-in only (the browser add-on's runner, docs/screens-design.md): every other
     * session, a signed-in ADMIN included, is refused. The role check of the live page is left out: the preview shows
     * what the role gets from the services, and the services check the roles.
     */
    @GetMapping("/draft/{name}")
    Map<String, Object> draft(@PathVariable String name, HttpServletRequest request) {
        Sessions.Session session = sessions.find(request)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "sign in first"));
        if (!session.testUser()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "the draft is for a test sign-in only");
        }
        Candidate candidate = candidates.get(name);
        return candidate == null ? runtime(name, null, (String) screen(name).get("definition"), null)
                : runtime(name, null, candidate.definition(), candidate.bundle());
    }

    /**
     * A picture of the screen as a role sees it, made by the browser add-on. Read only: the runner refuses every
     * request that is not a GET. Shows the real data of this box. The picture is in the answer as base64.
     */
    @PostMapping(path = "/{name}/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    synchronized Map<String, Object> preview(@PathVariable String name, @RequestBody Preview request) {
        if (!browser.on()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, Browser.OFF);
        }
        Map<String, Object> screen = screen(name);
        String version = request.version() == null ? "draft" : request.version();
        if (!version.equals("draft") && !version.equals("live")) {
            throw bad("version is draft or live");
        }
        if (version.equals("live") && screen.get("live_version") == null) {
            throw bad("screen '" + name + "' has no live version: preview the draft");
        }
        if (request.role() == null || request.role().isBlank()) {
            throw bad("role is required: a role code, or ADMIN");
        }
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("screen", name);
        job.put("version", version);
        job.put("role", request.role());
        job.put("params", request.params() == null ? Map.of() : request.params());
        String bundle = version.equals("draft") ? draftBundle(screen) : null;
        JsonNode picture = withCandidate(name, (String) screen.get("definition"), bundle, () -> browser.screenshot(job));
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("screen", name);
        answer.put("version", version);
        answer.put("role", request.role());
        answer.put("mediaType", "image/png");
        answer.put("image", picture.path("image").asText());
        answer.put("notes", picture.path("notes"));
        answer.put("blocked", picture.path("blocked"));
        answer.put("milliseconds", picture.path("milliseconds").asLong());
        StringBuilder note = new StringBuilder("Read only: the browser blocks every request that is not a GET, so "
                + "buttons that save were not pressed. The data shown is this box's real data, read as the test user "
                + "of the role.");
        picture.path("notes").forEach(each -> note.append(' ').append(each.asText()).append('.'));
        answer.put("note", note.toString());
        return answer;
    }

    private Map<String, Object> runtime(String name, Integer version, String definition, String bundle) {
        JsonNode page = Screens.tree(definition);
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("name", name);
        answer.put("version", version);
        if (ScreenProject.custom(page)) {
            if (bundle == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "No compiled React screen is available");
            answer.put("definition", ScreenProject.manifest(page));
            answer.put("bundle", Screens.tree(bundle));
        } else {
            answer.put("definition", page);
        }
        return answer;
    }

    private void checkBuild(Screens.Page page, List<String> problems) {
        try {
            build(page);
        } catch (ResponseStatusException e) {
            problems.add(e.getReason());
        }
    }

    private String build(Screens.Page page) {
        return "react".equals(page.kind()) ? projects.build(Screens.tree(page.definition())) : null;
    }

    String draftBundle(Map<String, Object> screen) {
        return build(Screens.read((String) screen.get("definition")));
    }

    <T> T withCandidate(String name, String definition, String bundle, Supplier<T> action) {
        candidates.put(name, new Candidate(definition, bundle));
        try {
            return action.get();
        } finally {
            candidates.remove(name);
        }
    }

    /** Screens a user with these roles may see: those of their menu entries, and the ones those open, and so on. */
    private Set<String> reachable(Set<String> roles) {
        Set<String> seen = new LinkedHashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        for (Map<String, Object> entry : jdbc.queryForList("select code, screen from adm_menu where screen is not null")) {
            if (!Collections.disjoint(menus.roles((String) entry.get("code")), roles)) {
                queue.add((String) entry.get("screen"));
            }
        }
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) {
                continue;
            }
            jdbc.queryForList("""
                    select v.definition from adm_screen s join adm_screen_version v
                    on v.screen = s.name and v.version = s.live_version where s.name = ?""", String.class, name)
                    .forEach(definition -> queue.addAll(Screens.read(definition).opens()));
        }
        return seen;
    }

    /** What the APIs and opened screens of a page lack: one line each. */
    private List<String> missing(Screens.Page page) {
        List<String> problems = new ArrayList<>();
        Map<String, List<String>> known = new LinkedHashMap<>();
        for (Screens.Api api : page.apis().stream().distinct().toList()) {
            if (jdbc.queryForList("select 1 from adm_service where name = ?", api.service()).isEmpty()) {
                problems.add(api.text() + ": there is no service '" + api.service() + "' (live or draft)");
                continue;
            }
            List<String> offered = known.computeIfAbsent(api.service(), this::apisOf);
            if (offered.stream().noneMatch(line -> matches(line, api))) {
                problems.add(api.text() + ": service '" + api.service() + "' offers no such API (live or draft)"
                        + (offered.isEmpty() ? "; it offers none" : "; it offers " + String.join(", ",
                                offered.stream().limit(10).toList())));
            }
        }
        for (String open : page.opens()) {
            if (jdbc.queryForList("select 1 from adm_screen where name = ?", open).isEmpty()) {
                problems.add("open '" + open + "': there is no such screen (live or draft)");
            }
        }
        return problems;
    }

    /** The APIs of a service: those of what runs and those written in its draft. */
    private List<String> apisOf(String service) {
        Set<String> apis = new LinkedHashSet<>();
        ServiceHost.Running running = services.running(service);
        if (running != null) {
            apis.addAll(running.apis);
        }
        Map<String, String> files = new LinkedHashMap<>();
        jdbc.query("select path, content from adm_service_file where service = ? order by path",
                row -> {
                    files.put(row.getString("path"), row.getString("content"));
                }, service);
        apis.addAll(DraftApis.of(service, files));
        return List.copyOf(apis);
    }

    /** Does a service's API line ("GET /api/s/x/{id}", method ANY allowed) offer what the screen calls? */
    static boolean matches(String line, Screens.Api api) {
        int space = line.indexOf(' ');
        String method = line.substring(0, space);
        if (!method.equals("ANY") && !method.equals(api.method())) {
            return false;
        }
        String[] offered = segments(line.substring(space + 1));
        String[] called = segments("/api/s/" + api.service() + api.path());
        if (offered.length != called.length) {
            return false;
        }
        for (int i = 0; i < offered.length; i++) {
            boolean variable = offered[i].startsWith("{") && offered[i].endsWith("}");
            if (!variable && !offered[i].equals(called[i])) {
                return false;
            }
        }
        return true;
    }

    private static String[] segments(String path) {
        return path.replaceAll("^/+|/+$", "").split("/+");
    }

    private Screens.Page read(JsonNode definition) {
        if (definition == null || definition.isNull()) {
            throw bad("definition is required: the page as a JSON object");
        }
        return definition.isTextual() ? Screens.read(definition.asText()) : Screens.read(definition);
    }

    Map<String, Object> screen(String name) {
        return jdbc.queryForList("select name, definition, scenarios::text as scenarios, live_version "
                + "from adm_screen where name = ?", name).stream().findFirst()
                .orElseThrow(() -> notFound("no screen called '" + name + "'"));
    }

    private Map<String, Object> version(String name, int version) {
        return jdbc.queryForList("select definition, scenarios::text as scenarios from adm_screen_version "
                + "where screen = ? and version = ?",
                name, version).stream().findFirst().orElseThrow(() -> notFound("no such version"));
    }

    private String bundle(String name, int version) {
        return jdbc.queryForObject("select bundle from adm_screen_version where screen = ? and version = ?",
                String.class, name, version);
    }

    private List<String> codes(String name, int version) {
        return implementations.codes("screen", name, version);
    }

    /** A fingerprint of what a version holds: its page and its scenarios. */
    static String hash(String definition, String scenarios) {
        return hash(definition, scenarios, null);
    }

    static String hash(String definition, String scenarios, String bundle) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(definition.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(scenarios.getBytes(StandardCharsets.UTF_8));
            if (bundle != null) {
                digest.update((byte) 0);
                digest.update(bundle.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
