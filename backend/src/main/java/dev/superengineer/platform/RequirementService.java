package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.conflict;
import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Requirements as items and links, with independent experience revisions for functional requirements.
 * New scope and new design are saved as drafts and agreed in a separate change.
 */
@Service
class RequirementService {

    record ItemChange(String ref, String code, String type, String title, String description, String status,
            Boolean reviewed, String module, String priority, String release,
            @JsonDeserialize(using = RequirementExperience.PatchDeserializer.class) JsonNode experience,
            String experienceStatus,
            Integer expectedVersion, Integer expectedExperienceVersion) {
        ItemChange(String ref, String code, String type, String title, String description, String status,
                Boolean reviewed, String module, String priority, String release) {
            this(ref, code, type, title, description, status, reviewed, module, priority, release, null, null, null, null);
        }
    }

    record LinkChange(String from, String relation, String to, String condition, String status, Boolean reviewed) {}

    record SaveRequest(String reason, List<ItemChange> items, List<LinkChange> links) {}

    private static final Map<String, String> PREFIXES = Map.of(
            "business_requirement", "BR",
            "functional_requirement", "FR",
            "business_rule", "RULE",
            "acceptance_criterion", "AC",
            "question", "Q",
            "non_functional", "NFR");
    private static final Set<String> PRIORITIES = Set.of("must", "should", "could", "wont");
    private static final Set<String> PLANNED_TYPES =
            Set.of("business_requirement", "functional_requirement", "non_functional");
    private static final Set<String> STATUSES = Set.of("draft", "agreed", "dropped");
    private static final Pattern ROLE_CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,49}");

    private final JdbcTemplate jdbc;

    private final ChangeLog changes;

    private final Dependencies dependencies;

    RequirementService(JdbcTemplate jdbc, ChangeLog changes, Dependencies dependencies) {
        this.jdbc = jdbc;
        this.changes = changes;
        this.dependencies = dependencies;
    }

    /** All changes are applied together, or none of them. */
    @Transactional
    Map<String, Object> save(SaveRequest request) {
        changes.reason(request.reason());
        List<ItemChange> items = request.items() == null ? List.of() : request.items();
        List<LinkChange> links = request.links() == null ? List.of() : request.links();
        if (items.isEmpty() && links.isEmpty()) {
            throw bad("give at least one item or link");
        }
        // One save at a time, which keeps version numbers and the can/cannot check safe.
        jdbc.execute("select pg_advisory_xact_lock(728001)");

        Map<String, String> refs = new HashMap<>();
        Set<Long> savedItems = new HashSet<>();
        Set<Long> savedLinks = new HashSet<>();
        Map<Long, String> changedAgreedItems = new LinkedHashMap<>();

        List<Map<String, Object>> itemResults = new ArrayList<>();
        for (ItemChange change : items) {
            itemResults.add(saveItem(change, request.reason(), refs, savedItems, changedAgreedItems));
        }
        List<Map<String, Object>> linkResults = new ArrayList<>();
        for (LinkChange change : links) {
            linkResults.add(saveLink(change, request.reason(), refs, savedLinks));
        }

        // Flag after everything is saved, so what was just saved is not flagged again.
        Set<String> flagged = new LinkedHashSet<>();
        changedAgreedItems.forEach((id, code) -> flag(id, code, savedItems, savedLinks, flagged));

        return Map.of("items", itemResults, "links", linkResults, "flagged_for_review", flagged);
    }

    private Map<String, Object> saveItem(ItemChange change, String reason, Map<String, String> refs,
            Set<Long> savedItems, Map<Long, String> changedAgreedItems) {
        checkStatus(change.status());
        Map<String, Object> current = change.code() == null ? null : findCurrent(change.code());

        String type = current == null ? change.type() : (String) current.get("type");
        boolean functional = "functional_requirement".equals(type);
        if (!functional && (change.experienceStatus() != null || change.expectedExperienceVersion() != null)) {
            throw bad("experience is only available on functional requirements");
        }
        int version = current == null ? 0 : (Integer) current.get("version");
        checkVersion(change.code(), "requirement", change.expectedVersion(), version);
        long id = current == null ? 0 : (Long) current.get("id");
        ExperienceRevision previous = functional && current != null
                ? currentExperience(id) : ExperienceRevision.EMPTY;
        checkVersion(change.code(), "experience", change.expectedExperienceVersion(), previous.version());
        ObjectNode experience = RequirementExperience.merge(previous.data(), change.experience(), type);
        boolean designEdited = !RequirementExperience.same(experience, previous.data());
        String designStatus = experienceStatus(change.experienceStatus(), previous, designEdited);

        String code;
        String outcome;
        if (current == null) {
            if (type == null || !(type.equals("role") || PREFIXES.containsKey(type))) {
                throw bad("a new item needs a type: " + String.join(", ", PREFIXES.keySet()) + " or role");
            }
            if (isBlank(change.title())) {
                throw bad("a new item needs a title");
            }
            if (change.status() != null && !change.status().equals("draft")) {
                throw bad("a new item is a draft; agree it in a later save");
            }
            code = newCode(type, change.code());
            id = jdbc.queryForObject("insert into req_item (code, type) values (?, ?) returning id",
                    Long.class, code, type);
            version = 1;
            insertItemVersion(id, version, change.title(), orEmpty(change.description()), "draft", reason, experience);
            outcome = "created";
        } else {
            code = (String) current.get("code");
            if (change.type() != null && !change.type().equals(type)) {
                throw bad(code + " is a " + type + "; the type of an item cannot change");
            }
            String title = isBlank(change.title()) ? (String) current.get("title") : change.title();
            String description = change.description() == null
                    ? (String) current.get("description") : change.description();
            boolean reworded = !title.equals(current.get("title")) || !description.equals(current.get("description"));
            String status = nextStatus(code, reworded, (String) current.get("status"), change.status());
            if (reworded || !status.equals(current.get("status"))) {
                boolean wasAgreed = jdbc.queryForObject(
                        "select count(*) from req_item_version where item_id = ? and status = 'agreed'",
                        Integer.class, id) > 0;
                insertItemVersion(id, ++version, title, description, status, reason, experience);
                if (wasAgreed && (reworded || status.equals("dropped"))) {
                    changedAgreedItems.put(id, code);
                }
                outcome = "updated";
            } else if (Boolean.TRUE.equals(change.reviewed())) {
                outcome = "reviewed";
            } else {
                outcome = "unchanged";
            }
        }
        if (!outcome.equals("unchanged")) {
            savedItems.add(id);
            jdbc.update("update req_item set needs_review = false, review_reason = '' where id = ?", id);
        }
        // An empty module code takes the item out of its module; leaving it out changes nothing.
        if (change.module() != null && moveToModule(id, code, change.module()) && outcome.equals("unchanged")) {
            outcome = "moved";
        }
        if (plan(id, code, change.priority(), change.release()) && outcome.equals("unchanged")) {
            outcome = "planned";
        }
        if (change.ref() != null) {
            refs.put(change.ref(), code);
        }
        int experienceVersion = previous.version();
        if (designEdited || !Objects.equals(designStatus, previous.status())) {
            jdbc.update("""
                    insert into req_experience_version
                        (item_id, version, based_on_requirement_version, status, experience, reason)
                    values (?, ?, ?, ?, ?::jsonb, ?)""", id, ++experienceVersion,
                    designEdited ? version : previous.basedOnRequirementVersion(), designStatus, experience.toString(),
                    reason);
            if (outcome.equals("unchanged")) {
                outcome = "updated";
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (change.ref() != null) {
            result.put("ref", change.ref());
        }
        result.put("code", code);
        result.put("version", version);
        result.put("status", findCurrent(code).get("status"));
        result.put("change", outcome);
        if (functional) {
            result.put("experienceVersion", experienceVersion);
            result.put("experienceStatus", designStatus);
        }
        return result;
    }

    private static void checkVersion(String code, String kind, Integer expected, int actual) {
        if (expected != null && expected != actual) {
            throw conflict("%s %s version conflict: expected %d, current version is %d"
                    .formatted(code == null ? "new item" : code, kind, expected, actual));
        }
    }

    private static String experienceStatus(String requested, ExperienceRevision previous, boolean edited) {
        if (requested != null && !Set.of("draft", "agreed").contains(requested)) {
            throw bad("experienceStatus must be draft or agreed");
        }
        if ("agreed".equals(requested) && (edited || previous.version() == 0)) {
            throw bad("save the design as a draft before agreeing it");
        }
        if ("draft".equals(requested) && !edited && previous.version() == 0) {
            throw bad("save experience content to create a draft");
        }
        return edited ? "draft" : requested == null ? previous.status() : requested;
    }

    private record ExperienceRevision(int version, String status, int basedOnRequirementVersion, ObjectNode data) {
        static final ExperienceRevision EMPTY = new ExperienceRevision(0, null, 0, RequirementExperience.read(null));
    }

    private ExperienceRevision currentExperience(long id) {
        return jdbc.query("""
                select version, status, based_on_requirement_version, experience::text
                from req_experience_version where item_id = ? order by version desc limit 1""",
                (row, index) -> new ExperienceRevision(row.getInt(1), row.getString(2), row.getInt(3),
                        RequirementExperience.read(row.getString(4))), id)
                .stream().findFirst().orElse(ExperienceRevision.EMPTY);
    }

    Map<String, Boolean> validateExperience(String code, JsonNode patch) {
        Map<String, Object> current = findCurrent(code);
        if (current == null) {
            throw notFound("no such item: " + code);
        }
        if (patch == null || patch.isNull()) {
            throw bad("experience is required");
        }
        RequirementExperience.merge(currentExperience((Long) current.get("id")).data(), patch, (String) current.get("type"));
        return Map.of("valid", true);
    }

    private boolean moveToModule(long itemId, String code, String module) {
        Long moduleId = module.isBlank() ? null : moduleId(module);
        if (moduleId != null && "role".equals(findCurrent(code).get("type"))) {
            throw bad("roles belong to no module: " + code);
        }
        return jdbc.update("update req_item set module_id = ? where id = ? and module_id is distinct from ?",
                moduleId, itemId, moduleId) > 0;
    }

    /** Priority and release: empty removes, left out keeps. Neither makes a new version. */
    private boolean plan(long itemId, String code, String priority, String release) {
        if (priority == null && release == null) {
            return false;
        }
        boolean setting = !isBlank(priority) || !isBlank(release);
        if (setting && !PLANNED_TYPES.contains((String) findCurrent(code).get("type"))) {
            throw bad("only business, functional and non-functional requirements have a priority or release: " + code);
        }
        int changed = 0;
        if (priority != null) {
            if (!priority.isBlank() && !PRIORITIES.contains(priority)) {
                throw bad("priority must be must, should, could or wont");
            }
            String value = priority.isBlank() ? null : priority;
            changed += jdbc.update("update req_item set priority = ? where id = ? and priority is distinct from ?",
                    value, itemId, value);
        }
        if (release != null) {
            Long releaseId = release.isBlank() ? null
                    : jdbc.queryForList("select id from req_release where code = ?", Long.class, release)
                            .stream().findFirst()
                            .orElseThrow(() -> bad("no such release: " + release
                                    + ". Use release_list or release_save"));
            changed += jdbc.update(
                    "update req_item set release_id = ? where id = ? and release_id is distinct from ?",
                    releaseId, itemId, releaseId);
        }
        return changed > 0;
    }

    private Long moduleId(String module) {
        return jdbc.queryForList("select id from module where code = ?", Long.class, module)
                .stream().findFirst()
                .orElseThrow(() -> bad("no such module: " + module + ". Use module_list or module_save"));
    }

    private Map<String, Object> saveLink(LinkChange change, String reason, Map<String, String> refs,
            Set<Long> savedLinks) {
        checkStatus(change.status());
        Map<String, Object> from = endpoint(change.from(), refs);
        Map<String, Object> to = endpoint(change.to(), refs);
        String relation = change.relation();
        String name = from.get("code") + " " + relation + " " + to.get("code");

        Integer allowed = jdbc.queryForObject(
                "select count(*) from req_relation_rule where relation = ? and from_type = ? and to_type = ?",
                Integer.class, relation, from.get("type"), to.get("type"));
        if (allowed == 0) {
            throw bad("not an allowed relation: " + from.get("type") + " " + relation + " " + to.get("type"));
        }

        Map<String, Object> current = jdbc.queryForList(
                "select * from req_link_current where from_item = ? and relation = ? and to_item = ?",
                from.get("id"), relation, to.get("id")).stream().findFirst().orElse(null);

        long id;
        int version;
        String status;
        String outcome;
        if (current == null) {
            if (change.status() != null && !change.status().equals("draft")) {
                throw bad("a new link is a draft; agree it in a later save: " + name);
            }
            checkLinkable(from, to, relation);
            id = jdbc.queryForObject("""
                    insert into req_link (from_item, from_type, relation, to_item, to_type)
                    values (?, ?, ?, ?, ?) returning id""",
                    Long.class, from.get("id"), from.get("type"), relation, to.get("id"), to.get("type"));
            version = 1;
            status = "draft";
            insertLinkVersion(id, version, orEmpty(change.condition()), status, reason);
            outcome = "created";
        } else {
            id = (Long) current.get("id");
            version = (Integer) current.get("version");
            String condition = change.condition() == null ? (String) current.get("condition") : change.condition();
            boolean reworded = !Objects.equals(condition, current.get("condition"));
            status = nextStatus(name, reworded, (String) current.get("status"), change.status());
            if (reworded || !status.equals(current.get("status"))) {
                if (!status.equals("dropped")) {
                    checkLinkable(from, to, relation);
                }
                insertLinkVersion(id, ++version, condition, status, reason);
                outcome = "updated";
            } else if (Boolean.TRUE.equals(change.reviewed())) {
                outcome = "reviewed";
            } else {
                outcome = "unchanged";
            }
        }
        if (!outcome.equals("unchanged")) {
            savedLinks.add(id);
            jdbc.update("update req_link set needs_review = false, review_reason = '' where id = ?", id);
        }
        return Map.of("link", name, "version", version, "status", status, "change", outcome);
    }

    /** New wording is always a draft. A dropped entry comes back as a draft. */
    private static String nextStatus(String name, boolean reworded, String current, String requested) {
        if (reworded) {
            if ("agreed".equals(requested)) {
                throw bad("changed content is a draft; agree it in a later save: " + name);
            }
            return "dropped".equals(requested) ? "dropped" : "draft";
        }
        if (requested == null) {
            return current;
        }
        if (current.equals("dropped") && requested.equals("agreed")) {
            throw bad("a dropped entry must go back to draft before it is agreed: " + name);
        }
        return requested;
    }

    private void checkLinkable(Map<String, Object> from, Map<String, Object> to, String relation) {
        for (Map<String, Object> end : List.of(from, to)) {
            if ("dropped".equals(end.get("status"))) {
                throw bad(end.get("code") + " is dropped and cannot be linked");
            }
        }
        if (relation.equals("depends_on")) {
            checkNoCycle((String) from.get("code"), (String) to.get("code"));
        }
        if (relation.equals("can") || relation.equals("cannot")) {
            String opposite = relation.equals("can") ? "cannot" : "can";
            Integer conflicts = jdbc.queryForObject("""
                    select count(*) from req_link_current
                    where from_item = ? and relation = ? and to_item = ? and status <> 'dropped'""",
                    Integer.class, from.get("id"), opposite, to.get("id"));
            if (conflicts > 0) {
                throw bad("contradiction: " + from.get("code") + " already has '" + opposite + "' for "
                        + to.get("code") + "; drop that link first");
            }
        }
    }

    private void checkNoCycle(String dependent, String prerequisite) {
        if (dependent.equals(prerequisite)) {
            throw bad(dependent + " cannot depend on itself");
        }
        List<String> back = dependencies.chain(prerequisite, dependent);
        if (!back.isEmpty()) {
            throw bad("that would make a cycle: " + dependent + " depends_on " + String.join(" depends_on ", back));
        }
    }

    /**
     * Marks the links of a changed item, and what is on their other end, as needing review. A dependency
     * counts one way only: a changed prerequisite affects what depends on it, not the reverse.
     */
    private void flag(long itemId, String code, Set<Long> savedItems, Set<Long> savedLinks, Set<String> flagged) {
        String reason = code + " changed";
        for (Map<String, Object> link : jdbc.queryForList("""
                select l.id, l.relation, f.code as from_code, t.code as to_code,
                       case when l.from_item = ? then l.to_item else l.from_item end as other
                from req_link_current l
                join req_item f on f.id = l.from_item
                join req_item t on t.id = l.to_item
                where (l.from_item = ? or l.to_item = ?) and l.status <> 'dropped'
                  and not (l.relation = 'depends_on' and l.from_item = ?)""", itemId, itemId, itemId, itemId)) {
            if (!savedLinks.contains((Long) link.get("id"))) {
                jdbc.update("update req_link set needs_review = true, review_reason = ? where id = ?",
                        reason, link.get("id"));
                flagged.add(link.get("from_code") + " " + link.get("relation") + " " + link.get("to_code"));
            }
            long other = (Long) link.get("other");
            if (!savedItems.contains(other)) {
                // A role does not change because a requirement did; the permission link is flagged instead.
                jdbc.queryForList("""
                        update req_item set needs_review = true, review_reason = ?
                        where id = ? and type <> 'role' returning code""", String.class, reason, other)
                        .forEach(flagged::add);
            }
        }
    }

    List<Map<String, Object>> find(String type, String status, Boolean needsReview, String text, String module,
            String priority, String release) {
        StringBuilder sql = new StringBuilder("""
                select code, type, title, status, version, needs_review, review_reason,
                       (select code from module m where m.id = c.module_id) as module,
                       priority, (select code from req_release r where r.id = c.release_id) as release
                from req_item_current c where true""");
        List<Object> args = new ArrayList<>();
        if (!isBlank(type)) {
            sql.append(" and type = ?");
            args.add(type);
        }
        if (!isBlank(status)) {
            sql.append(" and status = ?");
            args.add(status);
        }
        if (Boolean.TRUE.equals(needsReview)) {
            sql.append(' ').append("""
                    and (needs_review or exists (select 1 from req_link l
                        where l.needs_review and (l.from_item = c.id or l.to_item = c.id)))""");
        }
        if (!isBlank(text)) {
            sql.append(" and position(lower(?) in lower(code || ' ' || title || ' ' || description)) > 0");
            args.add(text);
        }
        if ("SHARED".equals(module)) {
            sql.append(" and module_id is null and type <> 'role'");
        } else if (!isBlank(module)) {
            // A module includes the modules under it.
            moduleId(module);
            sql.append("""
                     \n and module_id in (select m.id from module m left join module p on p.id = m.parent_id
                        where m.code = ? or p.code = ?)""");
            args.add(module);
            args.add(module);
        }
        // "none" finds what has not been decided yet, among the types that can have it.
        String planned = " and type in ('business_requirement', 'functional_requirement', 'non_functional')";
        if ("none".equalsIgnoreCase(priority)) {
            sql.append(planned).append(" and priority is null");
        } else if (!isBlank(priority)) {
            sql.append(" and priority = ?");
            args.add(priority);
        }
        if ("none".equalsIgnoreCase(release)) {
            sql.append(planned).append(" and release_id is null");
        } else if (!isBlank(release)) {
            sql.append(" and release_id = (select id from req_release where code = ?)");
            args.add(release);
        }
        sql.append(" order by type, id");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** All links, or those of one relation, or with an end in a module or the modules under it. */
    List<Map<String, Object>> links(String relation, String module) {
        StringBuilder sql = new StringBuilder("""
                select f.code as from, l.relation, t.code as to, l.condition, l.status, l.version,
                       l.needs_review, l.review_reason
                from req_link_current l
                join req_item f on f.id = l.from_item
                join req_item t on t.id = l.to_item
                where true""");
        List<Object> args = new ArrayList<>();
        if (!isBlank(relation)) {
            sql.append(" and l.relation = ?");
            args.add(relation);
        }
        if (!isBlank(module)) {
            moduleId(module);
            sql.append("""
                     \n and exists (select 1 from module m left join module p on p.id = m.parent_id
                        where (m.code = ? or p.code = ?) and m.id in (f.module_id, t.module_id))""");
            args.add(module);
            args.add(module);
        }
        sql.append(" order by l.id");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Map<String, Object> get(String code) {
        Map<String, Object> current = findCurrent(code);
        if (current == null) {
            throw notFound("no such item: " + code);
        }
        long id = (Long) current.remove("id");
        current.put("experience", RequirementExperience.read((String) current.get("experience")));
        if ("functional_requirement".equals(current.get("type"))) {
            List<Map<String, Object>> experienceHistory = jdbc.queryForList("""
                    select version, status, based_on_requirement_version as "basedOnRequirementVersion",
                           reason, created_at::text as created_at, experience::text as experience
                    from req_experience_version where item_id = ? order by version""", id);
            experienceHistory.forEach(revision -> revision.put("experience",
                    RequirementExperience.read((String) revision.get("experience"))));
            current.put("experience_history", experienceHistory);
            current.put("last_agreed_experience", experienceHistory.reversed().stream()
                    .filter(revision -> "agreed".equals(revision.get("status"))).findFirst().orElse(null));
            if (!experienceHistory.isEmpty()) {
                Map<String, Object> latest = experienceHistory.getLast();
                ObjectNode experience = ((ObjectNode) latest.get("experience")).deepCopy();
                experience.put("version", (Integer) latest.get("version"));
                experience.put("status", (String) latest.get("status"));
                experience.put("basedOnRequirementVersion", (Integer) latest.get("basedOnRequirementVersion"));
                current.put("experience", experience);
            }
        }
        current.put("created_at", current.get("created_at").toString());
        Object moduleId = current.remove("module_id");
        current.put("module", moduleId == null ? null
                : jdbc.queryForObject("select code from module where id = ?", String.class, moduleId));
        Object releaseId = current.remove("release_id");
        current.put("release", releaseId == null ? null
                : jdbc.queryForObject("select code from req_release where id = ?", String.class, releaseId));
        current.put("warnings", planWarnings(id, code));
        List<Map<String, Object>> history = jdbc.queryForList("""
                select version, title, description, status, reason, created_at::text as created_at,
                       experience::text as experience
                from req_item_version where item_id = ? order by version""", id);
        history.forEach(version -> version.put("experience",
                RequirementExperience.read((String) version.get("experience"))));
        current.put("last_agreed", history.reversed().stream()
                .filter(version -> "agreed".equals(version.get("status"))).findFirst().orElse(null));
        current.put("links", jdbc.queryForList("""
                select f.code as from, l.relation, t.code as to,
                       case when l.from_item = ? then t.title else f.title end as other_title,
                       l.condition, l.status, l.version, l.needs_review, l.review_reason
                from req_link_current l
                join req_item_current f on f.id = l.from_item
                join req_item_current t on t.id = l.to_item
                where l.from_item = ? or l.to_item = ?
                order by l.relation, l.id""", id, id, id));
        current.put("history", history);
        if (current.get("type").equals("business_requirement")
                || current.get("type").equals("functional_requirement")) {
            current.put("needs", dependencies.all(code, true));
            current.put("needed_by", dependencies.all(code, false));
        }
        current.put("timeline", changes.timeline(id));
        return current;
    }

    /** Where a direct prerequisite is wanted less, or later, than what depends on it. Nothing is stored. */
    private List<String> planWarnings(long itemId, String code) {
        List<String> warnings = new ArrayList<>();
        for (Map<String, Object> need : jdbc.queryForList("""
                select b.code, b.priority, br.code as release,
                       array_position(array['must','should','could','wont'], b.priority)
                           > array_position(array['must','should','could','wont'], a.priority) as lower,
                       ar.id is not null and (br.id is null
                           or (br.position, br.code) > (ar.position, ar.code)) as later
                from req_link_current l
                join req_item a on a.id = l.from_item
                join req_item b on b.id = l.to_item
                left join req_release ar on ar.id = a.release_id
                left join req_release br on br.id = b.release_id
                where l.from_item = ? and l.relation = 'depends_on' and l.status <> 'dropped'
                order by l.id""", itemId)) {
            if (Boolean.TRUE.equals(need.get("lower"))) {
                warnings.add(code + " depends on " + need.get("code") + ", which has a lower priority ("
                        + need.get("priority") + ")");
            }
            if (Boolean.TRUE.equals(need.get("later"))) {
                warnings.add(code + " depends on " + need.get("code") + (need.get("release") == null
                        ? ", which has no release" : ", which is in a later release (" + need.get("release") + ")"));
            }
        }
        return warnings;
    }

    private Map<String, Object> findCurrent(String code) {
        return jdbc.queryForList("select * from req_item_current where code = ?", code)
                .stream().findFirst().orElse(null);
    }

    private Map<String, Object> endpoint(String codeOrRef, Map<String, String> refs) {
        if (isBlank(codeOrRef)) {
            throw bad("a link needs from, relation and to");
        }
        Map<String, Object> item = findCurrent(refs.getOrDefault(codeOrRef, codeOrRef));
        if (item == null) {
            throw bad("no such item or ref: " + codeOrRef);
        }
        return item;
    }

    private String newCode(String type, String given) {
        if (type.equals("role")) {
            if (given == null || !ROLE_CODE.matcher(given).matches()) {
                throw bad("a role needs a code such as SALES_USER: capitals, digits and underscores");
            }
            return given;
        }
        if (given != null) {
            throw bad("no such item: " + given + ". Leave the code out for a new item; codes are generated");
        }
        int number = jdbc.queryForObject("""
                insert into req_code_counter (type, last_number) values (?, 1)
                on conflict (type) do update set last_number = req_code_counter.last_number + 1
                returning last_number""", Integer.class, type);
        return "%s-%02d".formatted(PREFIXES.get(type), number);
    }

    private void insertItemVersion(long id, int version, String title, String description, String status,
            String reason, ObjectNode experience) {
        jdbc.update("""
                insert into req_item_version (item_id, version, title, description, status, reason, experience)
                values (?, ?, ?, ?, ?, ?, ?::jsonb)""", id, version, title, description, status, reason,
                experience.toString());
    }

    private void insertLinkVersion(long id, int version, String condition, String status, String reason) {
        jdbc.update("insert into req_link_version (link_id, version, condition, status, reason) values (?, ?, ?, ?, ?)",
                id, version, condition, status, reason);
    }

    private static void checkStatus(String status) {
        if (status != null && !STATUSES.contains(status)) {
            throw bad("status must be draft, agreed or dropped");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
