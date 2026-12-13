package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Links from requirements to what implements them. A link records what the builder says it built; it proves nothing
 * about whether it works. Database triggers put every link and completion mark in the change record.
 */
@Service
class Implementations {

    /** A requirement to be linked, as it reads now. */
    record Target(long itemId, int version, String code) {}

    private static final String LINKS = """
            select code, title, kind, artifact as name, artifact_version as version, note,
                   created_at::text as created_at, current, outdated
            from adm_implementation_current""";

    private final JdbcTemplate jdbc;
    private final ChangeLog changes;

    Implementations(JdbcTemplate jdbc, ChangeLog changes) {
        this.jdbc = jdbc;
        this.changes = changes;
    }

    /** Checks the codes before anything is built. At least one is required: nothing is published unlinked. */
    List<Target> targets(List<String> codes) {
        if (codes == null || codes.isEmpty() || codes.size() > 100) {
            throw bad("requirements is required: the codes this implements, such as [\"FR-07\", \"RULE-06\"], at most 100");
        }
        List<Target> targets = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String code : new LinkedHashSet<>(codes)) {
            jdbc.query("""
                    select id, version from req_item_current
                    where code = ? and type <> 'role' and status <> 'dropped'""",
                    (row, n) -> new Target(row.getLong("id"), row.getInt("version"), code), code)
                    .stream().findFirst().ifPresentOrElse(targets::add, () -> unknown.add(String.valueOf(code)));
        }
        if (!unknown.isEmpty()) {
            throw bad("not a requirement that can be implemented (unknown, dropped or a role): "
                    + String.join(", ", unknown));
        }
        return targets;
    }

    /** Adds the links. Call inside a transaction that has given its reason to the change record. */
    void record(List<Target> targets, String kind, String name, int version, String note) {
        for (Target target : targets) {
            // A link made when the requirement read differently is replaced.
            jdbc.update("""
                    update adm_implementation set removed_at = now(), removed_note = 'linked again'
                    where item_id = ? and kind = ? and artifact = ? and artifact_version = ? and item_version <> ?
                      and removed_at is null""", target.itemId(), kind, name, version, target.version());
            jdbc.update("""
                    insert into adm_implementation (item_id, item_version, kind, artifact, artifact_version, note)
                    values (?, ?, ?, ?, ?, ?) on conflict do nothing""",
                    target.itemId(), target.version(), kind, name, version, note);
        }
    }

    /** The codes an artifact's version was linked to, to help whoever forgot to give them. */
    List<String> codes(String kind, String name, int version) {
        return jdbc.queryForList("""
                select code from adm_implementation_current
                where kind = ? and artifact = ? and artifact_version = ? order by code""",
                String.class, kind, name, version);
    }

    /**
     * Checks that something built exists, and gives its name. A migration is found by its number, so its name may be
     * left out.
     */
    String artifact(String kind, String name, Integer version) {
        if (version == null) {
            throw bad("version is required (for a migration its number)");
        }
        List<String> found = switch (kind == null ? "" : kind) {
            case "migration" -> jdbc.queryForList("select name from adm_migration where number = ?", String.class, version);
            case "process" -> jdbc.queryForList(
                    "select name from adm_definition where type = 'bpmn' and name = ? and version = ?",
                    String.class, name, version);
            case "service" -> jdbc.queryForList(
                    "select service from adm_service_version where service = ? and version = ?",
                    String.class, name, version);
            case "screen" -> jdbc.queryForList(
                    "select screen from adm_screen_version where screen = ? and version = ?",
                    String.class, name, version);
            default -> throw bad("kind is migration, process, service or screen");
        };
        if (found.isEmpty() || (name != null && !name.isBlank() && !name.equals(found.getFirst()))) {
            throw notFound("there is no such " + kind + " version");
        }
        return found.getFirst();
    }

    void remove(String code, String kind, String name, int version, String reason) {
        changes.reason(reason);
        if (jdbc.update("""
                update adm_implementation set removed_at = now(), removed_note = ?
                where item_id = (select id from req_item where code = ?) and kind = ? and artifact = ?
                  and artifact_version = ? and removed_at is null""", reason, code, kind, name, version) == 0) {
            throw notFound("there is no such link");
        }
    }

    /** Marks or unmarks a requirement as finished. Call inside a transaction. */
    void complete(String code, boolean complete, String reason) {
        changes.reason(reason);
        Target target = targets(code == null ? List.of() : List.of(code)).getFirst();
        int removed = jdbc.update("""
                update adm_completion set removed_at = now(), removed_note = ?
                where item_id = ? and removed_at is null""", reason, target.itemId());
        if (!complete) {
            if (removed == 0) {
                throw notFound(code + " is not marked complete");
            }
            return;
        }
        Integer linked = jdbc.queryForObject("""
                select count(*) from adm_implementation_current where item_id = ? and current and not outdated""",
                Integer.class, target.itemId());
        if (linked == null || linked == 0) {
            throw bad(code + " cannot be complete: nothing in use is linked to it as it reads now");
        }
        jdbc.update("insert into adm_completion (item_id, item_version, note) values (?, ?, ?)",
                target.itemId(), target.version(), reason);
    }

    /** One requirement: its progress, the completion mark and every link. */
    Map<String, Object> requirement(String code) {
        Map<String, Object> answer = new LinkedHashMap<>(jdbc.queryForList(
                        "select code, title, progress from adm_progress where code = ?", code)
                .stream().findFirst()
                .orElseThrow(() -> notFound("no such requirement: " + code)));
        answer.put("completion", jdbc.queryForList("""
                select m.note, m.created_at::text as created_at from adm_completion m join req_item i on i.id = m.item_id
                where i.code = ? and m.removed_at is null""", code).stream().findFirst().orElse(null));
        answer.put("links", jdbc.queryForList(LINKS + " where code = ? order by kind, artifact, artifact_version", code));
        return answer;
    }

    /** The links of artifacts. */
    List<Map<String, Object>> links(String kind, String name, Integer version) {
        StringBuilder where = new StringBuilder(" where kind = ?");
        List<Object> values = new ArrayList<>(List.of(kind));
        if (name != null && !name.isBlank()) {
            where.append(" and artifact = ?");
            values.add(name);
        }
        if (version != null) {
            where.append(" and artifact_version = ?");
            values.add(version);
        }
        return jdbc.queryForList(LINKS + where + " order by artifact, artifact_version, code", values.toArray());
    }

    /** Where everything stands, so that gaps can be seen. */
    List<Map<String, Object>> progress() {
        return jdbc.queryForList("select code, type, title, progress, links from adm_progress order by code");
    }
}
