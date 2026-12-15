package dev.superengineer.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/requirements")
class RequirementController {

    record ExperienceValidation(
            @JsonDeserialize(using = RequirementExperience.PatchDeserializer.class) JsonNode experience) {}

    private final RequirementService requirements;

    RequirementController(RequirementService requirements) {
        this.requirements = requirements;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> save(@RequestBody RequirementService.SaveRequest request) {
        return requirements.save(request);
    }

    @GetMapping
    List<Map<String, Object>> find(@RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Boolean needsReview,
            @RequestParam(required = false) String text,
            @RequestParam(required = false) String module,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String release) {
        return requirements.find(type, status, needsReview, text, module, priority, release);
    }

    /** Links, for views that need many at once. Item codes cannot be "links". */
    @GetMapping("/links")
    List<Map<String, Object>> links(@RequestParam(required = false) String relation,
            @RequestParam(required = false) String module) {
        return requirements.links(relation, module);
    }

    @PostMapping(path = "/{code}/experience/validate", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Boolean> validateExperience(@PathVariable String code, @RequestBody ExperienceValidation request) {
        return requirements.validateExperience(code, request.experience());
    }

    @GetMapping("/{code}")
    Map<String, Object> get(@PathVariable String code) {
        return requirements.get(code);
    }
}
