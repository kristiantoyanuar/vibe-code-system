package dev.superengineer.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnExpression("!environment.getProperty('MCP_BOX_OAUTH_ISSUER', '').isEmpty()")
class BoxOAuthAccounts {
    private final JdbcTemplate jdbc;

    BoxOAuthAccounts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** nginx does not expose this endpoint. The MCP server calls it over loopback after verifying a JWT. */
    @GetMapping("/api/internal/mcp-operator")
    ResponseEntity<Void> check(@RequestParam String subject) {
        return isOperator(subject) ? ResponseEntity.noContent().build() : ResponseEntity.status(403).build();
    }

    boolean isOperator(String subject) {
        int separator = subject.indexOf(':');
        if (separator <= 0) {
            return false;
        }
        try {
            return subject.equals(findSubject(Long.parseLong(subject.substring(0, separator))));
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    String findSubject(long userId) {
        return jdbc.query("""
                select u.created_at from sec_user u
                join sec_user_role r on r.user_id = u.id and r.role = 'ADMIN'
                where u.id = ? and u.active and not u.test_user and not u.must_change_password
                  and (u.locked_until is null or u.locked_until <= now())
                """, (row, i) -> userId + ":" + row.getTimestamp(1).toInstant(), userId)
                .stream().findFirst().orElse(null);
    }
}
