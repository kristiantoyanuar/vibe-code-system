package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The settings answer on the admin port only, so the MCP tools, which use the main port, cannot change their own
 * access. The decision answers on the main port only, for the MCP server; nginx does not expose it.
 */
@RestController
class McpAccessController {

    record Ask(String token, String subject, String client) {}

    record SettingsChange(Boolean tokenSignIn, Boolean oauthSignIn, List<String> oauthClients) {}

    record LevelChange(String level) {}

    record NewToken(String username, String name, Integer days) {}

    record Empty() {}

    private final McpAccess access;
    private final Sessions sessions;
    private final int adminPort;

    McpAccessController(McpAccess access, Sessions sessions, @Value("${admin.port:8082}") int adminPort) {
        this.access = access;
        this.sessions = sessions;
        this.adminPort = adminPort;
    }

    @PostMapping(path = "/api/internal/mcp-access", consumes = MediaType.APPLICATION_JSON_VALUE)
    McpAccess.Grant decide(@RequestBody Ask ask, HttpServletRequest request) {
        if (request.getLocalPort() == adminPort) {
            throw notFound("no such path");
        }
        if ((ask.token() == null) == (ask.subject() == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "send either token or subject");
        }
        return ask.token() != null ? access.byToken(ask.token()) : access.bySubject(ask.subject(), ask.client());
    }

    @GetMapping("/api/mcp-access")
    Map<String, Object> overview(HttpServletRequest request) {
        admin(request);
        return access.overview();
    }

    @GetMapping("/api/mcp-access/events")
    List<Map<String, Object>> events(HttpServletRequest request) {
        admin(request);
        return access.events();
    }

    @PutMapping(path = "/api/mcp-access/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> settings(@RequestBody SettingsChange change, HttpServletRequest request) {
        String actor = admin(request);
        // All three, so that a field left out never switches something off unnoticed.
        if (change.tokenSignIn() == null || change.oauthSignIn() == null || change.oauthClients() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "send tokenSignIn, oauthSignIn and oauthClients");
        }
        access.saveSettings(new McpAccess.Settings(change.tokenSignIn(), change.oauthSignIn(), change.oauthClients()),
                actor);
        return access.overview();
    }

    @PutMapping(path = "/api/mcp-access/users/{username}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> level(@PathVariable String username, @RequestBody LevelChange change,
            HttpServletRequest request) {
        access.saveLevel(username, change.level(), admin(request));
        return access.overview();
    }

    @PostMapping(path = "/api/mcp-access/tokens", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> create(@RequestBody NewToken token, HttpServletRequest request) {
        return access.createToken(token.username(), token.name(), token.days(), admin(request));
    }

    @PostMapping(path = "/api/mcp-access/tokens/{id}/revoke", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> revoke(@PathVariable long id, @RequestBody Empty ignored, HttpServletRequest request) {
        access.revokeToken(id, admin(request));
        return access.overview();
    }

    /** The signed-in ADMIN's name. AdminSignIn has let only an ADMIN through on this port. */
    private String admin(HttpServletRequest request) {
        if (request.getLocalPort() != adminPort || !AdminSignIn.isAdmin(sessions, request)) {
            throw notFound("no such path");
        }
        return sessions.find(request).orElseThrow(() -> notFound("no such path")).username();
    }
}
