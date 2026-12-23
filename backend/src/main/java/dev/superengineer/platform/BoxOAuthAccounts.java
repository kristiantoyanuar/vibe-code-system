package dev.superengineer.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnExpression("!environment.getProperty('MCP_BOX_OAUTH_ISSUER', '').isEmpty()")
class BoxOAuthAccounts {
    private final McpAccess access;

    BoxOAuthAccounts(McpAccess access) {
        this.access = access;
    }

    /**
     * For the Java MCP server, which knows no read-only level: only full access passes. nginx does not expose this.
     * The Rust server asks /api/internal/mcp-access instead. Goes when the Java server goes.
     */
    @GetMapping("/api/internal/mcp-operator")
    ResponseEntity<Void> check(@RequestParam String subject) {
        return access.hasFullAccess(subject) ? ResponseEntity.noContent().build() : ResponseEntity.status(403).build();
    }
}
