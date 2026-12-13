package dev.superengineer.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.function.Function;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriBuilder;

/** The main application's API. Its error messages are passed on to the MCP client. */
@Component
class MainApi {

    private final RestClient client = RestClient.create("http://127.0.0.1:8080");
    private final ObjectMapper json = new ObjectMapper();

    String get(Function<UriBuilder, URI> uri) {
        return call(() -> client.get().uri(uri).retrieve().body(String.class));
    }

    String post(Object body, Function<UriBuilder, URI> uri) {
        return call(() -> client.post().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(String.class));
    }

    String put(Object body, Function<UriBuilder, URI> uri) {
        return call(() -> client.put().uri(uri).contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(String.class));
    }

    private String call(java.util.function.Supplier<String> request) {
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            String message;
            try {
                message = json.readTree(e.getResponseBodyAsString()).path("message").asText();
            } catch (Exception unreadable) {
                message = "";
            }
            throw new IllegalArgumentException(message.isBlank() ? "HTTP " + e.getStatusCode().value() : message);
        } catch (RestClientException e) {
            throw new IllegalStateException("The main application is not reachable. Use server_health.");
        }
    }
}
