package dev.superengineer.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/** The MCP input shape for a component used in a screen requirement. */
record RequirementComponent(
        @JsonProperty(required = true)
        @JsonPropertyDescription("Stable ID unique in this tree, for example record-payment") String id,
        @JsonProperty(required = true)
        @JsonPropertyDescription("Component role such as page, section, field, button, table, or dialog") String type,
        @JsonProperty(required = false) Content content,
        @JsonProperty(required = false)
        @JsonPropertyDescription("Ordered components nested inside this item") List<RequirementComponent> children,
        @JsonProperty(required = false) Visibility visibility,
        @JsonProperty(required = false) List<State> states,
        @JsonProperty(required = false) List<Interaction> interactions,
        @JsonProperty(required = false)
        @JsonPropertyDescription("Component appearance or theme overrides. Use theme tokens where available.")
        Appearance appearance,
        @JsonProperty(required = false)
        @JsonPropertyDescription("How this item arranges its children") Layout layout,
        @JsonProperty(required = false) Accessibility accessibility,
        @JsonProperty(required = false)
        @JsonPropertyDescription("Collection and stable key used to repeat the item") Repeat repeat) {

    record Content(
            @JsonProperty(required = false) String label,
            @JsonProperty(required = false) String text,
            @JsonProperty(required = false) @JsonPropertyDescription("Value from screen data, such as invoice.balance")
            String binding,
            @JsonProperty(required = false) String format,
            @JsonProperty(required = false) String icon,
            @JsonProperty(required = false) String help) {}

    record Visibility(
            @JsonProperty(required = true) @JsonPropertyDescription("Condition for showing this item") String when) {}

    record State(
            @JsonProperty(required = true) @JsonPropertyDescription("For example disabled, loading, invalid or expanded")
            String name,
            @JsonProperty(required = true) String when,
            @JsonProperty(required = false) String feedback,
            @JsonProperty(required = false) Appearance appearance) {}

    record Interaction(
            @JsonProperty(required = true)
            @JsonPropertyDescription("For example activate, hover, focus, change or Escape") String trigger,
            @JsonProperty(required = false) String when,
            @JsonProperty(required = true) @JsonPropertyDescription("Observable result when triggered") String effect) {}

    record Appearance(
            @JsonProperty(required = false) String variant,
            @JsonProperty(required = false) String size,
            @JsonProperty(required = false) String width,
            @JsonProperty(required = false) String height,
            @JsonProperty(required = false) String minWidth,
            @JsonProperty(required = false) String maxWidth,
            @JsonProperty(required = false) String minHeight,
            @JsonProperty(required = false) String maxHeight,
            @JsonProperty(required = false) String typography,
            @JsonProperty(required = false) String foreground,
            @JsonProperty(required = false) String background,
            @JsonProperty(required = false) String border,
            @JsonProperty(required = false) String iconColor) {}

    record Layout(
            @JsonProperty(required = false) String direction,
            @JsonProperty(required = false) String alignment,
            @JsonProperty(required = false) String gap,
            @JsonProperty(required = false) String padding,
            @JsonProperty(required = false) String responsive) {}

    record Accessibility(
            @JsonProperty(required = false) String name,
            @JsonProperty(required = false) String description,
            @JsonProperty(required = false) String keyboard,
            @JsonProperty(required = false) String focusOnOpen,
            @JsonProperty(required = false) String announcement) {}

    record Repeat(
            @JsonProperty(required = true) String source,
            @JsonProperty(required = true) String key) {}
}
