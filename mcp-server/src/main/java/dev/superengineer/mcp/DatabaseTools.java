package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** The application's real tables, in the database schema "app", and the migrations that change them. */
@Component
class DatabaseTools {

    private static final String SQL = "PostgreSQL statements. Unqualified names are in the schema app. "
            + "No commit, rollback or savepoint. Money is numeric, never floating point";

    private final MainApi api;

    DatabaseTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "db_schema",
            description = "The application's tables that really exist (schema app): columns, constraints, indexes, "
                    + "triggers and row counts, then views, functions and types. Compare with datamodel_get.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String schema() {
        return api.get(uri -> uri.path("/api/db/schema").build());
    }

    @McpTool(name = "migration_list",
            description = "Applied database migrations in order. Give a number to read one with its SQL.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list(@McpToolParam(description = "Migration number", required = false) Integer number) {
        return number == null ? api.get(uri -> uri.path("/api/db/migrations").build())
                : api.get(uri -> uri.path("/api/db/migrations/{number}").build(number));
    }

    @McpTool(name = "migration_check",
            description = "Try a migration: it runs, the answer says what would change or why it fails, and "
                    + "everything is undone. 'dataLoss' lists removed or changed things that hold rows; values "
                    + "overwritten by an update are not detected.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String check(@McpToolParam(description = SQL) String sql) {
        return api.post(Map.of("sql", sql), uri -> uri.path("/api/db/check").build());
    }

    @McpTool(name = "migration_apply",
            description = "Apply a migration to the real database and record it for good; there is no undo, only "
                    + "another migration. First run migration_check, show the user the SQL and the result, and apply "
                    + "only after the user agrees. If it can lose data, ask the user to have a database backup taken "
                    + "first. If any statement fails, nothing changes.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String apply(
            @McpToolParam(description = "Short unique name, for example 'journal_tables'") String name,
            @McpToolParam(description = SQL) String sql,
            @McpToolParam(description = "What changes and why") String note,
            @McpToolParam(description = "Version of the data model this follows") Integer dataModelVersion,
            @McpToolParam(description = "Data model name, 'main' if left out", required = false) String dataModel) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("sql", sql);
        body.put("note", note);
        body.put("dataModelVersion", dataModelVersion);
        body.put("dataModel", dataModel);
        return api.post(body, uri -> uri.path("/api/db/migrations").build());
    }
}
