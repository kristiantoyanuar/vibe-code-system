package dev.superengineer.platform;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The change record is read-only. */
@RestController
@RequestMapping("/api/changes")
class ChangeController {

    private final ChangeLog changes;

    ChangeController(ChangeLog changes) {
        this.changes = changes;
    }

    @GetMapping
    List<Map<String, Object>> find(@RequestParam(required = false) String code,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) String since,
            @RequestParam(required = false) String until,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        return changes.find(code, module, service, kind, since, until, before, limit);
    }

    @GetMapping("/entries/{id}")
    Map<String, Object> entry(@PathVariable long id) {
        return changes.entry(id);
    }
}
