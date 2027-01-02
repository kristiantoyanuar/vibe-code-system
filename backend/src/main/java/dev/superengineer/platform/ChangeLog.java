package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Reads the change record. Database triggers write it; the application only says why, per transaction.
 */
@Service
class ChangeLog {

    private static final String ENTRIES = """
            select c.id, c.reason, c.created_at::text as created_at,
                   e.entity, e.field,
                   -- A service's file can be long: only its size is listed. The whole of it is read by entry number.
                   case when e.entity in ('service', 'screen', 'doc', 'document') and e.field like '%.%' then e.id end as entry,
                   case when e.entity in ('service', 'screen', 'doc', 'document') and e.field like '%.%' and e.old_value is not null
                        then (length(rtrim(e.old_value, E'\\n')) - length(replace(rtrim(e.old_value, E'\\n'), E'\\n', ''))
                              + 1) || ' lines' else e.old_value end as old_value,
                   case when e.entity in ('service', 'screen', 'doc', 'document') and e.field like '%.%' and e.new_value is not null
                        then (length(rtrim(e.new_value, E'\\n')) - length(replace(rtrim(e.new_value, E'\\n'), E'\\n', ''))
                              + 1) || ' lines' else e.new_value end as new_value,
                   coalesce(i.code, f.code || ' ' || l.relation || ' ' || t.code, m.code, r.code, e.service, e.menu, e.screen, e.doc, e.document) as code,
                   -- A requirement's title as it is now, to say which one the code means.
                   (select v.title from req_item_version v where v.item_id = e.item_id
                    order by v.version desc limit 1) as title
            from req_change c
            join req_change_entry e on e.change_id = c.id
            left join req_item i on i.id = e.item_id
            left join req_link l on l.id = e.link_id
            left join req_item f on f.id = l.from_item
            left join req_item t on t.id = l.to_item
            left join module m on m.id = e.module_id
            left join req_release r on r.id = e.release_id
            """;

    private final JdbcTemplate jdbc;

    ChangeLog(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Must be called inside the transaction that makes the changes. */
    void reason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw bad("reason is required");
        }
        jdbc.queryForObject("select set_config('app.change_reason', ?, true)", String.class, reason);
    }

    /** Everything that happened to an item and to the links on it, newest first. */
    List<Map<String, Object>> timeline(long itemId) {
        return changes(jdbc.queryForList(ENTRIES
                + "where e.item_id = ? or l.from_item = ? or l.to_item = ? order by c.id desc, e.id",
                itemId, itemId, itemId));
    }

    /** The changes of these items and of the links on them, newest first: a release's notes. */
    List<Map<String, Object>> of(List<Long> items, int limit) {
        if (items.isEmpty()) {
            return List.of();
        }
        String marks = String.join(", ", items.stream().map(id -> "?").toList());
        String where = "where e.field <> 'review_flag' and (e.item_id in (" + marks + ") or l.to_item in (" + marks + "))";
        String ids = "select distinct id from (" + ENTRIES + where + ") matching order by id desc limit ?";
        List<Object> twice = new ArrayList<>(items);
        twice.addAll(items);
        List<Object> all = new ArrayList<>(twice);
        all.addAll(twice);
        all.add(limit);
        return changes(jdbc.queryForList(
                ENTRIES + where + " and c.id in (" + ids + ") order by c.id desc, e.id", all.toArray()));
    }

    /** One entry with its whole old and new value. */
    Map<String, Object> entry(long id) {
        return jdbc.queryForList("""
                select e.entity, coalesce(e.service, e.screen, e.doc, e.document, '') as service, e.field, e.old_value, e.new_value
                from req_change_entry e where e.id = ?""", id)
                .stream().findFirst().orElseThrow(() -> notFound("no such entry"));
    }

    /** Changes newest first. When filtered, each change lists only the entries that match. */
    List<Map<String, Object>> find(String code, String module, String service, String kind, String since, String until,
            Long before, int limit) {
        StringBuilder where = new StringBuilder("where true");
        List<Object> args = new ArrayList<>();
        if (service != null && !service.isBlank()) {
            where.append(" and e.service = ?");
            args.add(service);
        }
        if (kind != null && !kind.isBlank()) {
            where.append(switch (kind) {
                case "services" -> " and e.entity = 'service'";
                case "requirements" -> " and e.entity not in ('service', 'menu', 'screen', 'doc', 'document')";
                case "menus" -> " and e.entity = 'menu'";
                case "screens" -> " and e.entity = 'screen'";
                case "documents" -> " and e.entity = 'document'";
                case "guide" -> " and e.entity = 'doc'";
                default -> throw bad("kind is requirements, services, menus, screens, documents or guide");
            });
        }
        if (code != null && !code.isBlank()) {
            Long item = jdbc.queryForList("select id from req_item where code = ?", Long.class, code)
                    .stream().findFirst().orElseThrow(() -> notFound("no such item: " + code));
            where.append(" and (e.item_id = ? or l.from_item = ? or l.to_item = ?"
                    + " or (e.entity = 'menu' and e.field = 'requirement' and (e.old_value = ? or e.new_value = ?)))");
            args.addAll(List.of(item, item, item, code, code));
        }
        if (module != null && !module.isBlank()) {
            // The module and those under it: their own changes, items in them now, and moves in or out.
            List<String> codes = jdbc.queryForList("""
                    select m.code from module m left join module p on p.id = m.parent_id
                    where m.code = ? or p.code = ?""", String.class, module, module);
            if (codes.isEmpty()) {
                throw notFound("no such module: " + module);
            }
            String in = String.join(", ", codes.stream().map(c -> "?").toList());
            String ids = "(select id from module where code in (" + in + "))";
            String items = "(select id from req_item where module_id in " + ids + ")";
            where.append(" and (e.module_id in ").append(ids)
                    .append(" or e.item_id in ").append(items)
                    .append(" or l.from_item in ").append(items)
                    .append(" or l.to_item in ").append(items)
                    // Menu entries that name, or named, a requirement now in the module.
                    .append(" or e.menu in (select x.menu from req_change_entry x join req_item n"
                            + " on n.code = x.old_value or n.code = x.new_value"
                            + " where x.entity = 'menu' and x.field = 'requirement' and n.module_id in ")
                    .append(ids).append(")")
                    .append(" or (e.field = 'module' and (e.old_value in (").append(in)
                    .append(") or e.new_value in (").append(in).append("))))");
            for (int i = 0; i < 7; i++) {
                args.addAll(codes);
            }
        }
        if (since != null && !since.isBlank()) {
            where.append(" and c.created_at >= ?");
            args.add(time(since));
        }
        if (until != null && !until.isBlank()) {
            where.append(" and c.created_at < ?");
            args.add(time(until));
        }
        if (before != null) {
            where.append(" and c.id < ?");
            args.add(before);
        }
        // The limit counts changes, not entries, so no change is cut in half.
        String ids = "select distinct id from (" + ENTRIES + where + ") matching order by id desc limit ?";
        List<Object> all = new ArrayList<>(args);
        all.addAll(args);
        all.add(Math.clamp(limit, 1, 500));
        return changes(jdbc.queryForList(
                ENTRIES + where + " and c.id in (" + ids + ") order by c.id desc, e.id", all.toArray()));
    }

    private static OffsetDateTime time(String value) {
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException e) {
            throw bad("give times like 2026-11-27T00:00:00+07:00");
        }
    }

    /** Groups entry rows, already ordered by change, into changes. */
    private static List<Map<String, Object>> changes(List<Map<String, Object>> rows) {
        Map<Object, Map<String, Object>> changes = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> change = changes.computeIfAbsent(row.get("id"), id -> {
                Map<String, Object> created = new LinkedHashMap<>();
                created.put("change", id);
                created.put("created_at", row.get("created_at"));
                created.put("reason", row.get("reason"));
                created.put("entries", new ArrayList<Map<String, Object>>());
                return created;
            });
            Map<String, Object> entry = new LinkedHashMap<>();
            for (String key : List.of("entity", "code", "title", "field", "old_value", "new_value", "entry")) {
                entry.put(key, row.get(key));
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> entries = (List<Map<String, Object>>) change.get("entries");
            entries.add(entry);
        }
        return List.copyOf(changes.values());
    }
}
