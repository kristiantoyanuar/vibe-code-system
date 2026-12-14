package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The browser add-on: a separate program (screen-runner/) that the main app calls on loopback. Where it is not
 * installed, {@code browser.url} is empty and everything here says "off".
 */
@Component
class Browser {

    static final String OFF = "no browser is installed here";
    /** Longer than the runner's own limit of 60 seconds, so that its answer arrives. */
    private static final Duration WAIT = Duration.ofSeconds(75);

    private final String url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final ObjectMapper json = new ObjectMapper();
    private volatile String cached = "off";
    private volatile long cachedAt;

    Browser(@Value("${browser.url:}") String url) {
        this.url = url == null ? "" : url.replaceAll("/+$", "");
    }

    boolean on() {
        return !url.isEmpty();
    }

    /** "off" without the add-on, otherwise "UP" or "DOWN". Kept for 4 seconds: the health check asks every 5. */
    String status() {
        if (!on()) {
            return "off";
        }
        long now = System.currentTimeMillis();
        if (now - cachedAt < 4000) {
            return cached;
        }
        String state;
        try {
            HttpResponse<Void> answer = http.send(HttpRequest.newBuilder(URI.create(url + "/health"))
                    .timeout(Duration.ofMillis(800)).build(), HttpResponse.BodyHandlers.discarding());
            state = answer.statusCode() == 200 ? "UP" : "DOWN";
        } catch (IOException | RuntimeException e) {
            state = "DOWN";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            state = "DOWN";
        }
        cached = state;
        cachedAt = now;
        return state;
    }

    /** The runner's answer to a job: the status and the body (a JSON object; {@code message} when it says no). */
    record Answer(int status, JsonNode body) {}

    /**
     * Sends a job to the runner. Only a runner that cannot be reached throws (502); what it answers, 200 or not, is
     * returned for the caller to read (a scenario run tells a time out, 504, from a refused job, 400).
     */
    Answer send(Map<String, Object> job) {
        if (!on()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, OFF);
        }
        try {
            HttpResponse<byte[]> answer = http.send(HttpRequest.newBuilder(URI.create(url + "/job"))
                    .timeout(WAIT).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(job))).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            JsonNode body;
            try {
                body = json.readTree(answer.body());
            } catch (IOException e) {
                body = json.createObjectNode();
            }
            if (body == null || !body.isObject()) {
                body = json.createObjectNode();
            }
            return new Answer(answer.statusCode(), body);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "the browser add-on is installed but does not answer (" + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw bad("interrupted");
        }
    }

    /** One picture: the runner's answer (image as base64, notes, blocked requests). Throws with a plain message. */
    JsonNode screenshot(Map<String, Object> job) {
        Answer answer = send(job);
        if (answer.status() == 200) {
            return answer.body();
        }
        String message = answer.body().hasNonNull("message") ? answer.body().get("message").asText()
                : "the browser add-on answered " + answer.status();
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, message);
    }
}
