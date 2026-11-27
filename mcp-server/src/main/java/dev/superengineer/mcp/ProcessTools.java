package dev.superengineer.mcp;

import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** BPMN processes. The main app checks and loads them when saved; services start and move runs. */
@Component
class ProcessTools {

    private static final String TYPE = "bpmn";
    private static final String NAME = "Process name, such as 'journal-approval'";

    private final DesignDocuments documents;

    ProcessTools(DesignDocuments documents) {
        this.documents = documents;
    }

    @McpTool(name = "process_list", description = "List the saved processs and their latest version.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return documents.list(TYPE);
    }

    @McpTool(name = "process_get", description = "Read a process, the latest version unless one is given.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String get(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "Version number", required = false) Integer version) {
        return documents.get(TYPE, name, version);
    }

    @McpTool(name = "process_save",
            description = "Save a process as a new version. Earlier versions are kept. Send the whole BPMN 2.0 XML. "
                    + "It is checked and refused with the reason if wrong, otherwise loaded at once, without a restart; "
                    + "only service code starts runs. Show the user the change and ask before saving, because a saved version "
                    + "cannot be edited or deleted and is the one new runs will use. Only processes the "
                    + "application has code for can be saved. Now: journal-approval, with waiting steps first-approval and "
                    + "second-approval (userTask id), actions PostJournal and ReturnToDraft (task with drools:taskName, "
                    + "namespace http://www.jboss.org/drools), and values amount, decision (\"approved\" or \"rejected\") "
                    + "and secondNeeded. Allowed elements: one startEvent, userTask, task, exclusiveGateway, endEvent, "
                    + "sequenceFlow and documentation; no scripts, data mappings, timers or sub-processes. A step has one line "
                    + "in and one out. A gateway forks (one in, two out) or joins. A fork names one line in default=, and the "
                    + "other has a conditionExpression such as decision = \"rejected\" or amount > 500000000 (only =, !=, <, "
                    + "<=, >, >=, and, or, not, brackets). Every path passes PostJournal or ReturnToDraft before an end.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false))
    String save(
            @McpToolParam(description = NAME) String name,
            @McpToolParam(description = "The complete document") String content,
            @McpToolParam(description = "What changed and why") String note,
            @McpToolParam(description = "Codes of the requirements this implements, such as FR-07 or RULE-06; at least one") java.util.List<String> requirements) {
        return documents.save(TYPE, name, content, note, requirements);
    }

    @McpTool(name = "process_versions", description = "List the versions of a process with their notes.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String versions(@McpToolParam(description = NAME) String name) {
        return documents.versions(TYPE, name);
    }
}
