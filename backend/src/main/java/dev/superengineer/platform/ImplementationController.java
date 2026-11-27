package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;

import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** What implements which requirement. JSON only, so a web page cannot post here. */
@RestController
@RequestMapping("/api/implementations")
class ImplementationController {

    record NewLinks(List<String> requirements, String kind, String name, Integer version, String reason) {}

    record Removal(String code, String kind, String name, Integer version, String reason) {}

    record Completion(String code, Boolean complete, String reason) {}

    private final Implementations implementations;
    private final ChangeLog changes;

    ImplementationController(Implementations implementations, ChangeLog changes) {
        this.implementations = implementations;
        this.changes = changes;
    }

    /** With code: one requirement. With kind: that artifact's links. With neither: where everything stands. */
    @GetMapping
    Object get(@RequestParam(required = false) String code, @RequestParam(required = false) String kind,
            @RequestParam(required = false) String name, @RequestParam(required = false) Integer version) {
        if (code != null) {
            return implementations.requirement(code);
        }
        return kind == null ? implementations.progress() : implementations.links(kind, name, version);
    }

    /** Links something that is already built. */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> link(@RequestBody NewLinks request) {
        changes.reason(request.reason());
        String name = implementations.artifact(request.kind(), request.name(), request.version());
        var targets = implementations.targets(request.requirements());
        implementations.record(targets, request.kind(), name, request.version(), request.reason());
        return Map.of("kind", request.kind(), "name", name, "version", request.version(),
                "linked", targets.stream().map(Implementations.Target::code).toList());
    }

    @PostMapping(path = "/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> remove(@RequestBody Removal request) {
        String name = implementations.artifact(request.kind(), request.name(), request.version());
        implementations.remove(request.code(), request.kind(), name, request.version(), request.reason());
        return Map.of("removed", true);
    }

    @PostMapping(path = "/complete", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> complete(@RequestBody Completion request) {
        if (request.complete() == null) {
            throw bad("complete is true or false");
        }
        implementations.complete(request.code(), request.complete(), request.reason());
        return implementations.requirement(request.code());
    }
}
