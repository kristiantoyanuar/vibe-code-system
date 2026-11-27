package dev.superengineer.platform;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Follows depends_on links that are not dropped, as far as they go. */
@Component
class Dependencies {

    private final JdbcTemplate jdbc;

    Dependencies(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The codes from one item to another it needs, directly or not; empty if it does not need it. */
    List<String> chain(String from, String to) {
        Map<String, String> reachedFrom = walk(from, edges(true));
        if (!reachedFrom.containsKey(to)) {
            return List.of();
        }
        List<String> chain = new ArrayList<>();
        for (String code = to; !code.equals(from); code = reachedFrom.get(code)) {
            chain.addFirst(code);
        }
        chain.addFirst(from);
        return chain;
    }

    /** Everything the item needs, or with needs false everything that needs it, nearest first. */
    List<Map<String, Object>> all(String code, boolean needs) {
        Map<String, Map<String, Object>> items = new LinkedHashMap<>();
        jdbc.queryForList("select code, title, status from req_item_current")
                .forEach(item -> items.put((String) item.get("code"), item));
        return walk(code, edges(needs)).entrySet().stream().map(reached -> {
            Map<String, Object> item = new LinkedHashMap<>(items.get(reached.getKey()));
            item.put("direct", reached.getValue().equals(code));
            return item;
        }).toList();
    }

    private Map<String, List<String>> edges(boolean needs) {
        Map<String, List<String>> edges = new LinkedHashMap<>();
        for (Map<String, Object> link : jdbc.queryForList("""
                select f.code as dependent, t.code as prerequisite
                from req_link_current l
                join req_item f on f.id = l.from_item
                join req_item t on t.id = l.to_item
                where l.relation = 'depends_on' and l.status <> 'dropped'
                order by l.id""")) {
            String dependent = (String) link.get("dependent");
            String prerequisite = (String) link.get("prerequisite");
            edges.computeIfAbsent(needs ? dependent : prerequisite, key -> new ArrayList<>())
                    .add(needs ? prerequisite : dependent);
        }
        return edges;
    }

    /** Breadth first. Maps each item reached to the one it was reached from. */
    private static Map<String, String> walk(String start, Map<String, List<String>> edges) {
        Map<String, String> reachedFrom = new LinkedHashMap<>();
        Queue<String> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            String code = queue.remove();
            for (String next : edges.getOrDefault(code, List.of())) {
                if (!next.equals(start) && reachedFrom.putIfAbsent(next, code) == null) {
                    queue.add(next);
                }
            }
        }
        return reachedFrom;
    }
}
