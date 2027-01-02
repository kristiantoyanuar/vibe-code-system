package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.*;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pictures of the document pages. The MCP server stores one given as text, or asks for an upload address that a file
 * can be sent to without passing through the agent. That address is public (nginx, PublicPort) and is its own
 * credential: a random token, good once, for ten minutes. Pictures are read only through the admin app.
 */
@RestController
@RequestMapping("/api/document-images")
class DocumentImageController {
    static final int MAX_BYTES = 5_000_000;
    private static final long TICKET_MILLIS = 10 * 60_000;
    private static final int MAX_TICKETS = 50;

    private record Ticket(String caller, long until) {}

    /** Kept in memory: a restart only means asking for a new address. */
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final int adminPort;

    DocumentImageController(JdbcTemplate jdbc, @Value("${admin.port:8082}") int adminPort) {
        this.jdbc = jdbc;
        this.adminPort = adminPort;
    }

    /** Stores {@code svg} or {@code content} (base64); with neither, answers with an upload address. */
    @PostMapping
    Map<String, Object> add(@RequestBody JsonNode input, HttpServletRequest request) {
        writing(request);
        String caller = input.path("caller").asText("unknown");
        String svg = input.path("svg").asText("");
        String base64 = input.path("content").asText("");
        if (svg.isBlank() && base64.isBlank()) return ticket(caller);
        if (!svg.isBlank() && !base64.isBlank()) throw bad("give svg or content, not both");
        byte[] content;
        if (!svg.isBlank()) {
            content = DocumentImages.svg(svg);
        } else {
            try {
                content = Base64.getMimeDecoder().decode(base64.strip());
            } catch (IllegalArgumentException e) {
                throw bad("content is not base64");
            }
        }
        return store(content, caller);
    }

    private synchronized Map<String, Object> ticket(String caller) {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(t -> t.until() < now);
        if (tickets.size() >= MAX_TICKETS) throw conflict("too many uploads are waiting; try again in a few minutes");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        tickets.put(token, new Ticket(caller, now + TICKET_MILLIS));
        return Map.of("uploadPath", "/api/document-images/upload/" + token, "method", "PUT",
                "expiresInSeconds", TICKET_MILLIS / 1000, "maxBytes", MAX_BYTES);
    }

    @PutMapping("/upload/{token}")
    Map<String, Object> upload(@PathVariable String token, HttpServletRequest request) throws IOException {
        writing(request);
        // Taken before the file is read: one try for each address.
        Ticket ticket = tickets.remove(token);
        if (ticket == null || ticket.until() < System.currentTimeMillis()) {
            throw notFound("this upload address is used up or has expired");
        }
        return store(request.getInputStream().readNBytes(MAX_BYTES + 1), ticket.caller());
    }

    private Map<String, Object> store(byte[] content, String caller) {
        if (content.length > MAX_BYTES) throw bad("a picture is at most " + MAX_BYTES + " bytes");
        String type = DocumentImages.type(content);
        String id = DocumentImages.id(content);
        jdbc.update("insert into adm_document_image (id, type, content, added_by) values (?, ?, ?, ?) "
                + "on conflict (id) do nothing", id, type, content, caller);
        return Map.of("id", id, "type", type, "bytes", content.length, "markdown", "![description](image:" + id + ")");
    }

    /** The admin app only reads. */
    private void writing(HttpServletRequest request) {
        if (request.getLocalPort() == adminPort) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    /** Opened on its own it is sandboxed and may load nothing, so that a drawing could not act as the box. */
    @GetMapping("/{id}")
    ResponseEntity<byte[]> get(@PathVariable String id) {
        return jdbc.query("select type, content from adm_document_image where id = ?", (row, n) -> ResponseEntity.ok()
                .header("Content-Type", row.getString("type"))
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
                .header("X-Content-Type-Options", "nosniff")
                .header("Cache-Control", "private, max-age=31536000, immutable")
                .body(row.getBytes("content")), id)
                .stream().findFirst().orElseThrow(() -> notFound("no such picture"));
    }
}
