package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform's appearance (docs/customization-design.md). {@code GET /api/appearance} is public, because the sign-in
 * page needs it, and answers the settings only. The history and the changes are platform API.
 */
@RestController
class AppearanceController {

    record Change(String appName, String reason, String changedBy) {}

    record Reset(Integer version, String reason, String changedBy) {}

    /** What applies where nothing was set. */
    private static final Map<String, String> DEFAULTS = Map.of("appName", "Super Engineer");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    AppearanceController(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The settings in use, every one of them. */
    @GetMapping("/api/appearance")
    Map<String, String> settings() {
        Map<String, String> settings = new LinkedHashMap<>(DEFAULTS);
        jdbc.queryForList("select settings::text from adm_appearance_version order by version desc limit 1",
                String.class).forEach(stored -> settings.putAll(read(stored)));
        return settings;
    }

    /** The settings in use and the versions they came from, newest first. */
    @GetMapping("/api/appearance/versions")
    Map<String, Object> history() {
        List<Map<String, Object>> versions = jdbc.query("""
                select version, settings::text, reason, changed_by, created_at
                from adm_appearance_version order by version desc limit 20""", (row, n) -> {
            Map<String, Object> version = new LinkedHashMap<>();
            version.put("version", row.getInt("version"));
            version.put("settings", read(row.getString("settings")));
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
    Map<String, Object> save(@RequestBody Change change) {
        if (change.appName() == null) {
            throw bad("give a setting to change: appName");
        }
        String name = change.appName().strip();
        if (name.length() > 40 || name.chars().anyMatch(Character::isISOControl)) {
            throw bad("appName is up to 40 characters, on one line");
        }
        lock();
        Map<String, String> stored = stored(null);
        if (name.isEmpty()) {
            stored.remove("appName");
        } else {
            stored.put("appName", name);
        }
        return add(stored, change.reason(), change.changedBy());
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
