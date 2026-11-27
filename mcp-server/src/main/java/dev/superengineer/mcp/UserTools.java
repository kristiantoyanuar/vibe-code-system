package dev.superengineer.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springaicommunity.mcp.annotation.McpTool;
import org.springaicommunity.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/** The application's users and their roles. No tool takes a password. */
@Component
class UserTools {

    private final MainApi api;

    UserTools(MainApi api) {
        this.api = api;
    }

    @McpTool(name = "role_list",
            description = "Roles a user can be given: the agreed role requirements and the built-in ADMIN.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String roles() {
        return api.get(uri -> uri.path("/api/roles").build());
    }

    @McpTool(name = "user_list",
            description = "The application's users with their roles, whether they are active or locked, whether they "
                    + "still have a temporary password, and when they last signed in.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    String list() {
        return api.get(uri -> uri.path("/api/users").build());
    }

    @McpTool(name = "user_save",
            description = "Create a user, or change one's name, roles or whether it is active. A new user gets a "
                    + "temporary password, shown only once: give it to the user, who must change it with POST "
                    + "/api/auth/password before using the application. Users cannot be deleted, only deactivated. "
                    + "Do this only as the user asks.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = false, idempotentHint = false, openWorldHint = false))
    String save(
            @McpToolParam(description = "Lower case user name such as ana; it cannot be changed later")
            String username,
            @McpToolParam(description = "Full name; needed for a new user", required = false) String displayName,
            @McpToolParam(description = "All the user's roles (see role_list); replaces the old list. Leave out to keep",
                    required = false) List<String> roles,
            @McpToolParam(description = "false stops the user and signs them out. Leave out to keep",
                    required = false) Boolean active) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("displayName", displayName);
        body.put("roles", roles);
        body.put("active", active);
        return api.post(body, uri -> uri.path("/api/users").build());
    }

    @McpTool(name = "user_password_reset",
            description = "Give a user a new temporary password, shown only once. The old one stops working, the user "
                    + "is unlocked and signed out everywhere. Do this only as the user asks.",
            annotations = @McpTool.McpAnnotations(
                    readOnlyHint = false, destructiveHint = true, idempotentHint = false, openWorldHint = false))
    String reset(@McpToolParam(description = "User name") String username) {
        return api.post(Map.of(), uri -> uri.path("/api/users/{username}/reset-password").build(username));
    }
}
