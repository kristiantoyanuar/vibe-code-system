package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The application's tables and the migrations that made them. JSON only, so a web page cannot post here. */
@RestController
@RequestMapping("/api/db")
class DatabaseController {

    record Script(String sql) {}

    record NewMigration(String name, String sql, String note, String dataModel, Integer dataModelVersion) {}

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_-]{1,59}");
    private static final int MAX_SQL = 200_000;

    private final JdbcTemplate jdbc;
    private final Migrations migrations;

    DatabaseController(JdbcTemplate jdbc, Migrations migrations) {
        this.jdbc = jdbc;
        this.migrations = migrations;
    }

    @GetMapping("/schema")
    Map<String, Object> schema() {
        return migrations.schema();
    }

    @GetMapping("/migrations")
    List<Map<String, Object>> list() {
        return jdbc.queryForList("""
                select number, name, note, data_model, data_model_version, applied_at::text as applied_at
                from adm_migration order by number""");
    }

    @GetMapping("/migrations/{number}")
    Map<String, Object> get(@PathVariable int number) {
        return jdbc.queryForList("""
                select number, name, note, data_model, data_model_version, applied_at::text as applied_at,
                       script as sql
                from adm_migration where number = ?""", number)
                .stream().findFirst()
                .orElseThrow(() -> notFound("no such migration"));
    }

    /** A script that fails is an ordinary answer here: finding that out is what a check is for. */
    @PostMapping(path = "/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> check(@RequestBody Script request) {
        String sql = script(request.sql());
        Map<String, Object> answer = new LinkedHashMap<>();
        try {
            Migrations.Report report = migrations.check(sql);
            answer.put("ok", true);
            answer.put("dataLoss", report.dataLoss());
            answer.put("changes", report.changes());
            answer.put("rows", report.rows());
        } catch (Migrations.Refused refused) {
            answer.put("ok", false);
            answer.put("error", refused.getMessage());
        }
        return answer;
    }

    @PostMapping(path = "/migrations", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> apply(@RequestBody NewMigration request) {
        String sql = script(request.sql());
        if (request.name() == null || !NAME.matcher(request.name()).matches()) {
            throw bad("name must be 2 to 60 characters: lower case letters, digits, hyphens and underscores");
        }
        if (request.note() == null || request.note().isBlank()) {
            throw bad("note is required: say what changes and why");
        }
        String model = request.dataModel() == null || request.dataModel().isBlank() ? "main" : request.dataModel();
        Integer version = request.dataModelVersion();
        if (version == null || jdbc.queryForObject("""
                select count(*) from adm_definition where type = 'data_model' and name = ? and version = ?""",
                Integer.class, model, version) == 0) {
            throw bad("dataModelVersion must be a saved version of the data model '" + model + "'");
        }
        try {
            return migrations.apply(request.name(), sql, request.note(), model, version);
        } catch (Migrations.Refused refused) {
            throw bad("nothing was changed: " + refused.getMessage());
        }
    }

    private static String script(String sql) {
        if (sql == null || sql.isBlank() || sql.length() > MAX_SQL || sql.indexOf('\0') >= 0) {
            throw bad("sql is required, up to " + MAX_SQL + " characters");
        }
        return sql;
    }
}
