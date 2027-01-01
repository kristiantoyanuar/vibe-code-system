package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform's appearance (docs/customization-design.md). {@code GET /api/appearance} is public, because the sign-in
 * page needs it, and answers the settings only. The history and the changes are platform API.
 */
@RestController
class AppearanceController {

    record Reset(Integer version, String reason, String changedBy) {}

    /** What a setting may hold. An empty value always means the default. */
    private sealed interface Rule {}

    private record Line(int max) implements Rule {}

    private record Lines(int max) implements Rule {}

    private record Choice(String... values) implements Rule {}

    /** #rrggbb. */
    private record Colour() implements Rule {}

    /** The name of a stored picture: set by uploading one, or to one an earlier version had. */
    private record Image() implements Rule {}

    /** Style sheet of the main app's own. */
    private record Css(int max) implements Rule {}

    record Upload(String slot, String content, String svg, String reason, String changedBy) {}

    private record Setting(String standard, Rule rule) {}

    /** Every setting, in the order it is answered. */
    private static final Map<String, Setting> SETTINGS = new LinkedHashMap<>();

    static {
        SETTINGS.put("appName", new Setting("Super Engineer", new Line(40)));
        SETTINGS.put("description", new Setting("", new Line(200)));
        SETTINGS.put("theme", new Setting("white", new Choice("white", "g10", "g90", "g100")));
        for (String colour : List.of("primaryColor", "linkColor", "backgroundColor", "headerColor",
                "sideMenuColor", "signInColor")) {
            SETTINGS.put(colour, new Setting("", new Colour()));
        }
        SETTINGS.put("font", new Setting("plex", new Choice("plex", "system", "serif")));
        SETTINGS.put("corners", new Setting("square", new Choice("square", "rounded")));
        SETTINGS.put("signInLayout", new Setting("centred", new Choice("centred", "split")));
        SETTINGS.put("signInHeading", new Setting("Sign in", new Line(60)));
        SETTINGS.put("signInText", new Setting("", new Lines(300)));
        SETTINGS.put("signInNotice", new Setting("", new Lines(1000)));
        for (String slot : List.of("logo", "favicon", "signInImage")) {
            SETTINGS.put(slot, new Setting("", new Image()));
        }
        SETTINGS.put("customCss", new Setting("", new Css(20_000)));
    }

    /**
     * What would let a style sheet load from elsewhere. A backslash is refused because it can spell any of the others
     * so that this does not see it.
     */
    private static final Pattern OUTSIDE_CSS = Pattern.compile("@import|url\\(|image-set\\(|src\\(|\\\\");

    private static final Pattern HEX = Pattern.compile("#[0-9a-f]{6}");

    /** The page and text colour of each Carbon theme. */
    private static final Map<String, String[]> THEMES = Map.of("white", new String[] {"#ffffff", "#161616"},
            "g10", new String[] {"#f4f4f4", "#161616"}, "g90", new String[] {"#262626", "#f4f4f4"},
            "g100", new String[] {"#161616", "#f4f4f4"});

    /** WCAG's least contrast for text. */
    private static final double READABLE = 4.5;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AppearanceController(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The settings in use, every one of them. */
    @GetMapping("/api/appearance")
    Map<String, String> settings() {
        return complete(stored(null));
    }

    /** The settings in use and the versions they came from, newest first. */
    @GetMapping("/api/appearance/versions")
    Map<String, Object> history() {
        List<Map<String, Object>> versions = jdbc.query("""
                select version, settings::text, reason, changed_by, created_at
                from adm_appearance_version order by version desc limit 20""", (row, n) -> {
            Map<String, Object> version = new LinkedHashMap<>();
            version.put("version", row.getInt("version"));
            Map<String, String> settings = read(row.getString("settings"));
            // Long, and twenty of them would crowd out the rest.
            settings.computeIfPresent("customCss", (name, css) -> "(" + css.length() + " characters)");
            version.put("settings", settings);
            version.put("reason", row.getString("reason"));
            version.put("changedBy", row.getString("changed_by"));
            version.put("createdAt", row.getTimestamp("created_at").toInstant().toString());
            return version;
        });
        return Map.of("settings", settings(), "versions", versions);
    }

    /** What is left out stays; an empty value goes back to the default. */
    @PostMapping(path = "/api/appearance", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody Map<String, Object> change) {
        Map<String, String> given = new LinkedHashMap<>();
        change.forEach((name, value) -> {
            if (name.equals("reason") || name.equals("changedBy") || value == null) {
                return;
            }
            Setting setting = SETTINGS.get(name);
            if (setting == null || !(value instanceof String text)) {
                throw bad("there is no text setting '" + name + "'; the settings are " + SETTINGS.keySet());
            }
            given.put(name, checked(name, setting.rule(), text));
        });
        if (given.isEmpty()) {
            throw bad("give a setting to change: " + SETTINGS.keySet());
        }
        lock();
        Map<String, String> stored = stored(null);
        given.forEach((name, value) -> {
            if (value.isEmpty()) {
                stored.remove(name);
            } else {
                stored.put(name, value);
            }
        });
        given.forEach((name, value) -> {
            if (!value.isEmpty() && SETTINGS.get(name).rule() instanceof Image && jdbc
                    .queryForList("select 1 from adm_appearance_image where id = ?", value).isEmpty()) {
                throw bad("there is no picture " + value + "; upload one with appearance_image_save");
            }
        });
        requireReadable(complete(stored));
        return add(stored, (String) change.get("reason"), (String) change.get("changedBy"));
    }

    /** Stores a picture and puts it in its place, as a new version. */
    @PostMapping(path = "/api/appearance/images", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> upload(@RequestBody Upload upload) {
        AppearanceImages.Picture picture = AppearanceImages.read(upload.slot(), upload.content(), upload.svg());
        lock();
        jdbc.update("insert into adm_appearance_image (id, type, content) values (?, ?, ?) on conflict (id) do nothing",
                picture.id(), picture.type(), picture.content());
        Map<String, String> stored = stored(null);
        stored.put(upload.slot(), picture.id());
        return add(stored, upload.reason(), upload.changedBy());
    }

    /**
     * A picture, public because the sign-in page shows it. Opened on its own it is sandboxed and may load nothing, so
     * that a script inside an SVG drawing could not act as the box.
     */
    @GetMapping("/api/appearance/images/{id}")
    ResponseEntity<byte[]> image(@PathVariable String id) {
        return jdbc.query("select type, content from adm_appearance_image where id = ?", (row, n) -> ResponseEntity.ok()
                .header("Content-Type", row.getString("type"))
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
                .header("X-Content-Type-Options", "nosniff")
                // The name changes with the content.
                .header("Cache-Control", "public, max-age=31536000, immutable")
                .body(row.getBytes("content")), id)
                .stream().findFirst().orElseThrow(() -> notFound("no such picture"));
    }

    private static String checked(String name, Rule rule, String value) {
        String text = value.replace("\r\n", "\n").strip();
        if (text.isEmpty()) {
            return "";
        }
        switch (rule) {
            case Line line -> require(text, name, line.max(), false);
            case Lines lines -> require(text, name, lines.max(), true);
            case Choice choice -> {
                if (!List.of(choice.values()).contains(text)) {
                    throw bad(name + " is one of " + String.join(", ", choice.values()));
                }
            }
            case Image image -> {
            }
            case Css css -> {
                if (text.length() > css.max()) {
                    throw bad(name + " is up to " + css.max() + " characters");
                }
                if (OUTSIDE_CSS.matcher(text.toLowerCase(Locale.ROOT)).find()) {
                    throw bad(name + " may not use @import, url(), image-set(), src() or a backslash; "
                            + "upload pictures with appearance_image_save");
                }
            }
            case Colour colour -> {
                text = text.toLowerCase(Locale.ROOT);
                if (!HEX.matcher(text).matches()) {
                    throw bad(name + " is a colour written as #rrggbb");
                }
            }
        }
        return text;
    }

    private static void require(String text, String name, int max, boolean lines) {
        if (text.length() > max || text.chars().anyMatch(c -> Character.isISOControl(c) && !(lines && c == '\n'))) {
            throw bad(name + " is up to " + max + " characters" + (lines ? "" : ", on one line"));
        }
    }

    /**
     * Refuses colours that would hide text. The header, side menu and sign-in colours need no check: the pages put
     * light or dark text on them, whichever reads better.
     */
    private static void requireReadable(Map<String, String> settings) {
        String[] theme = THEMES.get(settings.get("theme"));
        String background = settings.get("backgroundColor").isEmpty() ? theme[0] : settings.get("backgroundColor");
        if (contrast(background, theme[1]) < READABLE) {
            throw bad("backgroundColor is too close to the text of the theme " + settings.get("theme")
                    + "; choose another colour or theme");
        }
        String primary = settings.get("primaryColor");
        if (!primary.isEmpty() && contrast(primary, "#ffffff") < READABLE) {
            throw bad("primaryColor is too light for the white text of buttons");
        }
        String link = settings.get("linkColor");
        if (!link.isEmpty() && contrast(link, background) < READABLE) {
            throw bad("linkColor is too close to the page colour " + background);
        }
    }

    private static double contrast(String one, String other) {
        double a = luminance(one), b = luminance(other);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(String hex) {
        double[] weights = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int n = 0; n < 3; n++) {
            double part = Integer.parseInt(hex.substring(1 + 2 * n, 3 + 2 * n), 16) / 255.0;
            sum += weights[n] * (part <= 0.04045 ? part / 12.92 : Math.pow((part + 0.055) / 1.055, 2.4));
        }
        return sum;
    }

    private static Map<String, String> complete(Map<String, String> stored) {
        Map<String, String> settings = new LinkedHashMap<>();
        SETTINGS.forEach((name, setting) -> settings.put(name, stored.getOrDefault(name, setting.standard())));
        return settings;
    }

    /** Back to the settings of an earlier version, or to the defaults without one. Itself a new version. */
    @PostMapping(path = "/api/appearance/reset", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> reset(@RequestBody Reset reset) {
        lock();
        return add(reset.version() == null ? new LinkedHashMap<>() : stored(reset.version()), reset.reason(),
                reset.changedBy());
    }

    /** One change at a time. Not a table lock: that needs the right to update, which nobody has on a history. */
    private void lock() {
        jdbc.execute("select pg_advisory_xact_lock(hashtext('adm_appearance_version'))");
    }

    /** What a version holds; without a number the one in use, which is empty before the first save. */
    private Map<String, String> stored(Integer version) {
        List<String> found = version == null
                ? jdbc.queryForList("select settings::text from adm_appearance_version order by version desc limit 1",
                        String.class)
                : jdbc.queryForList("select settings::text from adm_appearance_version where version = ?",
                        String.class, version);
        if (version != null && found.isEmpty()) {
            throw notFound("no appearance version " + version);
        }
        return found.isEmpty() ? new LinkedHashMap<>() : read(found.get(0));
    }

    private Map<String, Object> add(Map<String, String> stored, String reason, String changedBy) {
        if (reason == null || reason.isBlank()) {
            throw bad("a reason is needed; it is kept in the history");
        }
        try {
            jdbc.update("""
                    insert into adm_appearance_version (version, settings, reason, changed_by)
                    select coalesce(max(version), 0) + 1, ?::jsonb, ?, ? from adm_appearance_version""",
                    json.writeValueAsString(stored), reason.strip(), changedBy);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        return Map.of("settings", settings(), "version",
                jdbc.queryForObject("select max(version) from adm_appearance_version", Integer.class));
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> read(String stored) {
        try {
            return json.readValue(stored, LinkedHashMap.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
