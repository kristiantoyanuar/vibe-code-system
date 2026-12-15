package dev.superengineer.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

@Component
class RequirementTools {

    record ItemChange(
            @JsonProperty(required = false)
            @JsonPropertyDescription("Temporary name for a new item, so links in the same call can point to it")
            String ref,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Existing item to change. Leave out for a new item, except a role, "
                    + "where it is the role name such as SALES_USER")
            String code,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Needed for a new item: business_requirement, functional_requirement, "
                    + "business_rule, acceptance_criterion, question, non_functional or role")
            String type,
            @JsonProperty(required = false) String title,
            @JsonProperty(required = false) String description,
            @JsonProperty(required = false)
            @JsonPropertyDescription("draft, agreed or dropped. New or reworded items are always draft")
            String status,
            @JsonProperty(required = false)
            @JsonPropertyDescription("true to clear the review flag when nothing needs to change")
            Boolean reviewed,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Module code such as FIN-GL. Empty removes it; leave out to keep. Not for roles")
            String module,
            @JsonProperty(required = false)
            @JsonPropertyDescription("must, should, could or wont. Empty removes it; leave out to keep. Only "
                    + "business, functional and non-functional requirements")
            String priority,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Release code. Empty removes it; leave out to keep. Same types as priority")
            String release,
            @JsonProperty(required = false)
            @JsonPropertyDescription("UX, UI and design details for a functional requirement. Omitted or null fields "
                    + "keep their values. Blank text clears an individual property. Changes make a new draft.")
            Experience experience) {}

    record Experience(
            @JsonProperty(required = false) @JsonPropertyDescription("How the user completes the task") Ux ux,
            @JsonProperty(required = false) @JsonPropertyDescription("What the interface shows and does") Ui ui,
            @JsonProperty(required = false) @JsonPropertyDescription("How the chosen screen is laid out and styled")
            Design design) {}

    record Ux(
            @JsonProperty(required = false) @JsonPropertyDescription("Actor, goal and preconditions") String userGoal,
            @JsonProperty(required = false) @JsonPropertyDescription("Entry points and outcomes after completion or cancellation")
            String entryExit,
            @JsonProperty(required = false) @JsonPropertyDescription("Steps, decisions and handoffs") String taskFlow,
            @JsonProperty(required = false) @JsonPropertyDescription("Failures, retry and which edits are preserved")
            String exceptionsRecovery,
            @JsonProperty(required = false) @JsonPropertyDescription("Accessibility, devices, languages and locales")
            String accessibilityContext) {}

    record Ui(
            @JsonProperty(required = false) @JsonPropertyDescription("Fields, totals, statuses, units and labels") String information,
            @JsonProperty(required = false) @JsonPropertyDescription("Inputs, actions, defaults, validation and confirmations")
            String inputsActions,
            @JsonProperty(required = false) @JsonPropertyDescription("Visibility and availability by role and record state")
            String roleRecordState,
            @JsonProperty(required = false) @JsonPropertyDescription("Loading, empty, success and failure states") String screenStates,
            @JsonProperty(required = false) @JsonPropertyDescription("Messages and focus after errors or dialogs") String feedbackFocus,
            @JsonProperty(required = false) @JsonPropertyDescription("Behavior at supported screen sizes") String responsiveBehavior,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Ordered screen component tree. Supply the complete tree to replace it, an empty "
                    + "array to clear it, or omit it to keep it.")
            List<RequirementComponent> componentTree) {}

    record Design(
            @JsonProperty(required = false) @JsonPropertyDescription("Screen name and wireframe, prototype or draft reference")
            String screenReference,
            @JsonProperty(required = false) @JsonPropertyDescription("Placement and order of content and actions")
            String layoutHierarchy,
            @JsonProperty(required = false) @JsonPropertyDescription("Carbon components, patterns and any deviations")
            String componentsPatterns,
            @JsonProperty(required = false) @JsonPropertyDescription("Typography, spacing, color, icons and theme tokens")
            String visualStyling,
            @JsonProperty(required = false) @JsonPropertyDescription("Design variants for states that change the layout or interaction")
            String stateVariants) {}

    record LinkChange(
            @JsonPropertyDescription("Item code or ref") String from,
            @JsonPropertyDescription("refines (functional to business requirement), constrains (rule to "
                    + "functional), verifies (acceptance criterion to functional), blocks (question to business "
                    + "or functional), can or cannot (role to functional), depends_on (functional to functional, or "
                    + "business to business: 'from' cannot work without 'to')")
            String relation,
            @JsonPropertyDescription("Item code or ref") String to,
            @JsonProperty(required = false)
            @JsonPropertyDescription("Limit on the link, for example 'only own branch'")
            String condition,
            @JsonProperty(required = false)
            @JsonPropertyDescription("draft, agreed or dropped. A new link is a draft; dropped unlinks")
            String status,
            @JsonProperty(required = false) Boolean reviewed) {}

    private final MainApi api;

    RequirementTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "requirement_save",
            description = "Add or change requirements (including roles) and the links and permissions between them, all or nothing. "
                    + "Every change is kept as a new version. Only fields that are given are changed. "
                    + "Mark items agreed only after the user has agreed them.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false))
    String saveItems(
            @McpToolParam(description = "Why these changes are made; kept in the history") String reason,
            @McpToolParam(description = "Items to add or change", required = false) List<ItemChange> items,
            @McpToolParam(description = "Links to add, change or drop", required = false) List<LinkChange> links) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reason", reason);
        body.put("items", items);
        body.put("links", links);
        return api.post(body, uri -> uri.path("/api/requirements").build());
    }

    @McpTool(name = "requirement_list", description = "List requirement items, optionally filtered.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String findItems(
            @McpToolParam(description = "Item type", required = false) String type,
            @McpToolParam(description = "draft, agreed or dropped", required = false) String status,
            @McpToolParam(description = "true for items, or items with links, flagged for review",
                    required = false) Boolean needsReview,
            @McpToolParam(description = "Words to find in code, title or description", required = false)
            String text,
            @McpToolParam(description = "Module code, including the modules under it, or SHARED for those in none",
                    required = false) String module,
            @McpToolParam(description = "must, should, could, wont, or none for not set", required = false)
            String priority,
            @McpToolParam(description = "Release code, or none for not set", required = false) String release) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("type", type);
        values.put("status", status);
        values.put("needsReview", needsReview);
        values.put("text", text);
        values.put("module", module);
        values.put("priority", priority);
        values.put("release", release);
        values.values().removeIf(java.util.Objects::isNull);
        // Values go in as variables, so characters such as & and + are encoded.
        return api.get(uri -> {
            uri.path("/api/requirements");
            values.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
            return uri.build(values);
        });
    }

    @McpTool(name = "requirement_link_list",
            description = "Links between requirements, including dropped ones (see status).",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String findLinks(
            @McpToolParam(description = "Relation, such as depends_on", required = false) String relation,
            @McpToolParam(description = "Module code; links with an end in it or in the modules under it",
                    required = false) String module) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("relation", relation);
        values.put("module", module);
        values.values().removeIf(java.util.Objects::isNull);
        return api.get(uri -> {
            uri.path("/api/requirements/links");
            values.keySet().forEach(name -> uri.queryParam(name, "{" + name + "}"));
            return uri.build(values);
        });
    }

    @McpTool(name = "requirement_get",
            description = "One requirement item with its current and last agreed version, links, version history "
                    + "and timeline of every change to it and its links. Functional versions include experience "
                    + "(UX requirements, UI requirements including any component tree, and design specifications). "
                    + "For business and functional requirements, "
                    + "'needs' and 'needed_by' follow dependencies all the way. 'warnings' name prerequisites that have "
                    + "a lower priority or a later release.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String getItem(@McpToolParam(description = "Item code, such as FR-01 or SALES_USER") String code) {
        return api.get(uri -> uri.path("/api/requirements/{code}").build(code));
    }
}
