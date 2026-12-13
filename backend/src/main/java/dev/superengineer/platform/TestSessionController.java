package dev.superengineer.platform;

import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Test sign-in for the runner. The platform API on 127.0.0.1:8080 only: nginx has no path for it (box/nginx.conf), and
 * the admin port refuses it, so an admin session cannot mint one either. Needs the browser add-on to be installed.
 */
@RestController
@RequestMapping("/api/test-sessions")
class TestSessionController {

    record Mint(String role) {}

    record End(String token) {}

    private final TestSessions tests;
    private final Browser browser;
    private final int adminPort;

    TestSessionController(TestSessions tests, Browser browser, @Value("${admin.port:8082}") int adminPort) {
        this.tests = tests;
        this.browser = browser;
        this.adminPort = adminPort;
    }

    /** The token is in this answer and nowhere else. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> mint(@RequestBody Mint request, HttpServletRequest http) {
        refuse(http);
        TestSessions.Minted minted = tests.mint(request.role());
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("token", minted.token());
        answer.put("username", minted.username());
        answer.put("minutes", minted.minutes());
        return answer;
    }

    @PostMapping(path = "/end", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> end(@RequestBody End request, HttpServletRequest http) {
        refuse(http);
        return Map.of("ended", tests.end(request.token()));
    }

    private void refuse(HttpServletRequest http) {
        if (http.getLocalPort() == adminPort) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "not on the admin port");
        }
        if (!browser.on()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, Browser.OFF);
        }
    }
}
