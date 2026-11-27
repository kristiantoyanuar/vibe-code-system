package dev.superengineer.mcp;

import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** The application's data model: which tables and fields it has. */
@Component
class DataModelTools {

    private static final String TYPE = "data_model";
    private static final String NAME = "Data model name, for example 'main'";

    private final DesignDocuments documents;

    DataModelTools(DesignDocuments documents) {
        this.documents = documents;
    }

    @McpTool(name = "datamodel_list", description = "List the saved data models and their latest version.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return documents.list(TYPE);
    }

    @McpTool(name = "datamodel_get", description = "Read a data model, the latest version unless one is given.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String get(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "Version number", required = false) Integer version) {
        return documents.get(TYPE, name, version);
    }

    @McpTool(name = "datamodel_save",
            description = "Save a data model as a new version. Earlier versions are kept. Send the whole document. "
                    + "The text is stored only: no database tables are created.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false))
    String save(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "The complete document") String content,
            @McpToolParam(description = "What changed and why", required = false) String note) {
        return documents.save(TYPE, name, content, note);
    }

    @McpTool(name = "datamodel_versions", description = "List the versions of a data model with their notes.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String versions(@McpToolParam(description = NAME) String name) {
        return documents.versions(TYPE, name);
    }
}
