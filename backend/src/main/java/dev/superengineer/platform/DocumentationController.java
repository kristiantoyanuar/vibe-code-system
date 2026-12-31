package dev.superengineer.platform;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the admin app's generated documentation is built from (docs/admin-information-architecture.md, section 4).
 * Read only, and built from the current data at every call. One call each, because reading requirement by requirement
 * would be hundreds of calls.
 */
@RestController
@RequestMapping("/api/documentation")
class DocumentationController {

    private final JdbcTemplate jdbc;
    private final RequirementService requirements;
    private final ServiceHost host;
    private final ChangeLog changes;

    DocumentationController(JdbcTemplate jdbc, RequirementService requirements, ServiceHost host, ChangeLog changes) {
        this.changes = changes;
        this.jdbc = jdbc;
        this.requirements = requirements;
        this.host = host;
    }

    /** Every item that is not dropped with its text, the latest UX, UI and design notes, and every link in use. */
    @GetMapping("/specification")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Map<String, Object> specification() {
        Map<Object, Map<String, Object>> experience = new LinkedHashMap<>();
        jdbc.query("""
                select distinct on (e.item_id) e.item_id, e.status, e.experience::text as experience
                from req_experience_version e order by e.item_id, e.version desc""", row -> {
            experience.put(row.getLong("item_id"), Map.of("status", row.getString("status"),
                    "experience", RequirementExperience.read(row.getString("experience"))));
        });
        List<Map<String, Object>> items = jdbc.queryForList("""
                select i.id, i.code, i.type, i.title, i.description, i.status, i.version, m.code as module, r.code as release,
                       i.priority
                from req_item_current i
                left join module m on m.id = i.module_id
                left join req_release r on r.id = i.release_id
                where i.status <> 'dropped'
                order by i.code""");
        for (Map<String, Object> item : items) {
            Map<String, Object> notes = experience.get(item.remove("id"));
            if (notes != null) {
                item.put("experience", notes.get("experience"));
                item.put("experienceStatus", notes.get("status"));
            }
        }
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("items", items);
        answer.put("links", requirements.links(null, null).stream()
                .filter(link -> !"dropped".equals(link.get("status"))).toList());
        return answer;
    }

    /**
     * What changed in a release's requirements, from the change record: the release's items, and the links onto them
     * (rules, criteria, permissions). The newest 200 changes.
     */
    @GetMapping("/release-notes/{release}")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<Map<String, Object>> releaseNotes(@PathVariable String release) {
        return changes.of(jdbc.queryForList("""
                select i.id from req_item i join req_release r on r.id = i.release_id where r.code = ?""", Long.class,
                release), 200);
    }

    /** The services, processes and screens that are in use, each with the requirement codes linked to what runs. */
    @GetMapping("/reference")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Map<String, Object> reference() {
        Map<String, List<String>> codes = new LinkedHashMap<>();
        jdbc.query("""
                select distinct kind, artifact, code from adm_implementation_current where current
                order by kind, artifact, code""", row -> {
            codes.computeIfAbsent(row.getString("kind") + ":" + row.getString("artifact"), k -> new ArrayList<>())
                    .add(row.getString("code"));
        });

        List<Map<String, Object>> services = new ArrayList<>();
        jdbc.query("""
                select s.name, s.live_version, v.files::text as files
                from adm_service s join adm_service_version v on v.service = s.name and v.version = s.live_version
                order by s.name""", row -> {
            String name = row.getString("name");
            ServiceHost.Running running = host.running(name);
            Map<String, Object> service = new LinkedHashMap<>();
            service.put("name", name);
            service.put("version", row.getInt("live_version"));
            service.put("apis", running == null ? List.of() : running.apis);
            service.put("actions", running == null ? List.of() : running.actions);
            service.put("readme", ServiceHost.files(row.getString("files")).get("README.md"));
            service.put("requirements", codes.getOrDefault("service:" + name, List.of()));
            services.add(service);
        });

        List<Map<String, Object>> processes = new ArrayList<>();
        jdbc.query("""
                select distinct on (name) name, version, note, content from adm_definition
                where type = 'bpmn' order by name, version desc""", row -> {
            Map<String, Object> process = new LinkedHashMap<>();
            String name = row.getString("name");
            process.put("name", name);
            process.put("version", row.getInt("version"));
            process.put("note", row.getString("note"));
            try {
                process.put("flow", ProcessReader.flow(name, row.getString("content")));
            } catch (ProcessReader.Refused refused) {
                process.put("problem", refused.getMessage());
            }
            process.put("requirements", codes.getOrDefault("process:" + name, List.of()));
            processes.add(process);
        });

        List<Map<String, Object>> screens = new ArrayList<>();
        jdbc.query("""
                select s.name, s.live_version, v.definition
                from adm_screen s join adm_screen_version v on v.screen = s.name and v.version = s.live_version
                order by s.name""", row -> {
            String name = row.getString("name");
            Screens.Page page = Screens.read(row.getString("definition"));
            Map<String, Object> screen = new LinkedHashMap<>();
            screen.put("name", name);
            screen.put("version", row.getInt("live_version"));
            screen.put("title", page.title());
            screen.put("kind", page.kind());
            screen.put("apis", page.apis().stream().map(Screens.Api::text).distinct().sorted().toList());
            screen.put("requirements", codes.getOrDefault("screen:" + name, List.of()));
            screens.add(screen);
        });
        return Map.of("services", services, "processes", processes, "screens", screens);
    }
}
