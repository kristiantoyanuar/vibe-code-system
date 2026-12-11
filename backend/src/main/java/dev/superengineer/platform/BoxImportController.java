package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Import of a box (docs/box-migration.md). Like export, answered on the admin port only: on the main port every path
 * here does not exist. The admin filter has already required an ADMIN, except for {@code /status}, which tells
 * anybody the state and an ADMIN more. What replaces the box needs the typed phrase in a header on top.
 */
@RestController
@RequestMapping("/api/import")
class BoxImportController {

    private final BoxImport imports;
    private final BoxMaintenance maintenance;
    private final Sessions sessions;
    private final int adminPort;

    BoxImportController(BoxImport imports, BoxMaintenance maintenance, Sessions sessions,
            @Value("${admin.port:8082}") int adminPort) {
        this.imports = imports;
        this.maintenance = maintenance;
        this.sessions = sessions;
        this.adminPort = adminPort;
    }

    @GetMapping("/status")
    Map<String, Object> status(HttpServletRequest request) {
        onlyAdminPort(request);
        // During the swap nothing may read the database, not even to find out who is asking.
        if (maintenance.isOn() || !AdminSignIn.isAdmin(sessions, request)) {
            return imports.state();
        }
        return imports.details();
    }

    /** The zip file itself is the body: one stream, no form. */
    @PutMapping
    Map<String, Object> stage(HttpServletRequest request) throws IOException {
        onlyAdminPort(request);
        String type = request.getContentType();
        if (type == null || !type.toLowerCase().startsWith("application/zip")) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "send the file with Content-Type: application/zip");
        }
        return imports.stage(request.getInputStream(), request.getContentLengthLong());
    }

    @PostMapping(value = "/apply", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> apply(HttpServletRequest request, @RequestHeader(value = "X-Confirm", required = false) String confirm,
            @RequestBody Map<String, Object> body) {
        onlyAdminPort(request);
        confirmed(confirm);
        return imports.apply();
    }

    @PostMapping(value = "/rollback", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> rollback(HttpServletRequest request, @RequestHeader(value = "X-Confirm", required = false) String confirm,
            @RequestBody Map<String, Object> body) {
        onlyAdminPort(request);
        confirmed(confirm);
        return imports.rollback();
    }

    @PostMapping(value = "/cancel", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> cancel(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        onlyAdminPort(request);
        imports.cancel();
        return imports.state();
    }

    @DeleteMapping("/previous")
    Map<String, Object> deletePrevious(HttpServletRequest request,
            @RequestHeader(value = "X-Confirm", required = false) String confirm) {
        onlyAdminPort(request);
        confirmed(confirm);
        imports.deletePrevious();
        return imports.state();
    }

    private void onlyAdminPort(HttpServletRequest request) {
        if (request.getLocalPort() != adminPort) {
            throw notFound("no such path");
        }
    }

    private static void confirmed(String confirm) {
        if (!BoxImport.PHRASE.equals(confirm)) {
            throw bad("send the header X-Confirm: " + BoxImport.PHRASE);
        }
    }
}
