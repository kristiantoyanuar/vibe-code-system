package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.bad;
import static dev.superengineer.platform.ApiErrors.notFound;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Menu entries of the main app. {@code /api/menus} manages them and, like the rest of the platform API, needs no
 * sign-in. {@code /api/menu} is what the signed-in user sees. Hiding an entry protects nothing: each service checks
 * the roles itself.
 */
@RestController
@RequestMapping("/api")
class MenuController {

    record MenuChange(String code, String title, String section, String screen, List<String> requirements,
            Integer position, String place, String reason) {}

    /** The top bar is small. */
    private static final int MAX_HEADER = 3;

    record Removal(String reason) {}

    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{1,49}");

    private final JdbcTemplate jdbc;
    private final ChangeLog changes;
    private final Sessions sessions;

    MenuController(JdbcTemplate jdbc, ChangeLog changes, Sessions sessions) {
        this.jdbc = jdbc;
        this.changes = changes;
        this.sessions = sessions;
    }

    /** Every entry with the roles that see it, in menu order. */
    @GetMapping("/menus")
    List<Map<String, Object>> list() {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("select code, title, section, screen, position, place from adm_menu")) {
            String code = (String) row.get("code");
            Map<String, Object> entry = new LinkedHashMap<>(row);
            entry.put("requirements", jdbc.queryForList("""
                    select i.code from adm_menu_requirement r join req_item i on i.id = r.item_id
                    where r.menu = ? order by i.code""", String.class, code));
            entry.put("path", path(code));
            entry.put("roles", roles(code));
            entries.add(entry);
        }
        // A section takes the place of its first entry.
        Map<List<Object>, Integer> starts = new HashMap<>();
        for (Map<String, Object> entry : entries) {
            starts.merge(sectionOf(entry), (Integer) entry.get("position"), Math::min);
        }
        entries.sort((a, b) -> {
            int order = Arrays.compare(sortKey(a, starts), sortKey(b, starts));
            return order != 0 ? order : ((String) a.get("code")).compareTo((String) b.get("code"));
        });
        return entries;
    }

    /** The entries of the signed-in user: those that one of the user's roles can use. */
    @GetMapping("/menu")
    List<Map<String, Object>> mine(HttpServletRequest request) {
        Sessions.Session session = sessions.find(request)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "sign in first"));
        if (session.mustChangePassword()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "change your temporary password first");
        }
        List<Map<String, Object>> mine = new ArrayList<>(list());
        mine.removeIf(entry -> Collections.disjoint((List<?>) entry.get("roles"), session.roles()));
        // Which roles there are for an entry is not the user's business.
        mine.forEach(entry -> entry.remove("roles"));
        return mine;
    }

    /** Creates an entry, or changes one. What is left out of a change stays. A new one goes last unless placed. */
    @PostMapping(path = "/menus", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> save(@RequestBody MenuChange change) {
        String code = change.code();
        if (code == null || !CODE.matcher(code).matches()) {
            throw bad("code is 2 to 50 lower case letters, digits and hyphens, starting with a letter");
        }
        String title = change.title() == null || change.title().isBlank() ? null : change.title().trim();
        if (title != null && title.length() > 60) {
            throw bad("title is up to 60 characters");
        }
        if (change.section() != null && change.section().trim().length() > 40) {
            throw bad("section is up to 40 characters");
        }
        String screenName = change.screen() == null ? null : change.screen().trim();
        if (screenName != null && !screenName.isEmpty() && !Screens.NAME.matcher(screenName).matches()) {
            throw bad("screen is a screen name: 2 to 50 lower case letters, digits and hyphens");
        }
        if (screenName != null && !screenName.isEmpty()
                && jdbc.queryForList("select 1 from adm_screen where name = ?", screenName).isEmpty()) {
            throw bad("there is no screen '" + screenName + "' (draft or live)");
        }
        if (change.place() != null && !change.place().equals("side") && !change.place().equals("header")) {
            throw bad("place is side or header");
        }
        changes.reason(change.reason());
        jdbc.execute("lock table adm_menu in exclusive mode");
        Map<String, Object> current = jdbc
                .queryForList("select title, section, screen, position, place from adm_menu where code = ?", code)
                .stream().findFirst().orElse(null);
        if (current == null && (title == null || change.requirements() == null)) {
            throw bad("a new entry needs a title and requirements");
        }
        List<Long> items = change.requirements() == null ? null : items(change.requirements());
        Integer position = change.position() != null ? change.position()
                : current != null ? (Integer) current.get("position")
                : jdbc.queryForObject("select coalesce(max(position), 0) + 1 from adm_menu", Integer.class);

        // Left out keeps the section, empty takes the entry out of it.
        String section = change.section() == null ? current == null ? null : (String) current.get("section")
                : change.section().isBlank() ? null : change.section().trim();
        // The same for the screen: left out keeps it, empty makes the entry open the placeholder again.
        String screen = screenName == null ? current == null ? null : (String) current.get("screen")
                : screenName.isEmpty() ? null : screenName;
        String place = change.place() != null ? change.place()
                : current != null ? (String) current.get("place") : "side";
        if (place.equals("header")) {
            checkHeader(code, screen);
        }
        if (current == null) {
            jdbc.update("insert into adm_menu (code, title, section, screen, position, place) values (?, ?, ?, ?, ?, ?)",
                    code, title, section, screen, position, place);
        } else {
            jdbc.update("update adm_menu set title = ?, section = ?, screen = ?, position = ?, place = ? where code = ?",
                    Objects.requireNonNullElse(title, (String) current.get("title")), section, screen, position, place,
                    code);
        }
        if (items != null) {
            List<Long> had = jdbc.queryForList("select item_id from adm_menu_requirement where menu = ?", Long.class,
                    code);
            for (Long item : had) {
                if (!items.contains(item)) {
                    jdbc.update("delete from adm_menu_requirement where menu = ? and item_id = ?", code, item);
                }
            }
            for (Long item : items) {
                if (!had.contains(item)) {
                    jdbc.update("insert into adm_menu_requirement (menu, item_id) values (?, ?)", code, item);
                }
            }
            if (roles(code).isEmpty()) {
                throw bad("nobody would see this entry: no role has an agreed 'can' link to "
                        + String.join(" or ", change.requirements()));
            }
        }
        return Map.of("code", code, "change", current == null ? "created" : "updated", "roles", roles(code));
    }

    @PostMapping(path = "/menus/{code}/remove", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Map<String, Object> remove(@PathVariable String code, @RequestBody Removal removal) {
        changes.reason(removal.reason());
        jdbc.execute("lock table adm_menu in exclusive mode");
        jdbc.update("delete from adm_menu_requirement where menu = ?", code);
        if (jdbc.update("delete from adm_menu where code = ?", code) == 0) {
            throw notFound("no menu entry '" + code + "'");
        }
        return Map.of("code", code, "change", "removed");
    }

    /** A header entry shows a React screen, and there is room for a few. */
    private void checkHeader(String code, String screen) {
        if (screen == null) {
            throw bad("a header entry needs a screen");
        }
        boolean react = jdbc.queryForList("select definition from adm_screen where name = ?", String.class, screen)
                .stream().anyMatch(definition -> ScreenProject.custom(Screens.tree(definition)));
        if (!react) {
            throw bad("a header entry needs a React screen; '" + screen + "' is not one");
        }
        Integer others = jdbc.queryForObject("select count(*) from adm_menu where place = 'header' and code <> ?",
                Integer.class, code);
        if (others >= MAX_HEADER) {
            throw bad("the header has room for " + MAX_HEADER + " entries");
        }
    }

    /** The ids of the requirements, which must all be usable and in one module. */
    private List<Long> items(List<String> codes) {
        if (codes.isEmpty() || codes.size() > 20) {
            throw bad("requirements is 1 to 20 requirement codes, such as [\"FR-25\"]");
        }
        Set<Long> items = new LinkedHashSet<>();
        Set<Object> modules = new LinkedHashSet<>();
        for (String code : codes) {
            Map<String, Object> item = jdbc.queryForList("""
                    select id, module_id from req_item_current
                    where code = ? and type <> 'role' and status <> 'dropped'""", code)
                    .stream().findFirst()
                    .orElseThrow(() -> bad("not a requirement an entry can use (unknown, dropped or a role): " + code));
            items.add((Long) item.get("id"));
            modules.add(item.get("module_id"));
        }
        if (modules.size() > 1) {
            throw bad("the requirements of one entry must be in the same module");
        }
        return List.copyOf(items);
    }

    /** Roles with an agreed 'can' link to one of the entry's requirements. */
    List<String> roles(String menu) {
        return jdbc.queryForList("""
                select distinct f.code from adm_menu_requirement m
                join req_item_current t on t.id = m.item_id and t.status <> 'dropped'
                join req_link_current l on l.to_item = t.id and l.relation = 'can' and l.status = 'agreed'
                join req_item_current f on f.id = l.from_item and f.status <> 'dropped'
                where m.menu = ? order by f.code""", String.class, menu);
    }

    /** The entry's module from the top, empty without one. If a later move split them, the first code's counts. */
    private List<Map<String, String>> path(String menu) {
        List<Map<String, String>> path = new ArrayList<>();
        jdbc.query("""
                select m.code, m.name, p.code as parent_code, p.name as parent_name
                from adm_menu_requirement r
                join req_item i on i.id = r.item_id
                left join module m on m.id = i.module_id
                left join module p on p.id = m.parent_id
                where r.menu = ? order by i.code limit 1""", row -> {
            if (row.getString("parent_code") != null) {
                path.add(Map.of("code", row.getString("parent_code"), "name", row.getString("parent_name")));
            }
            if (row.getString("code") != null) {
                path.add(Map.of("code", row.getString("code"), "name", row.getString("name")));
            }
        }, menu);
        return path;
    }

    /** The module and section of an entry. */
    private static List<Object> sectionOf(Map<String, Object> entry) {
        return Arrays.asList(entry.get("path"), entry.get("section"));
    }

    /**
     * Entries without a module first, then by module, a module's own entries before those of modules under it.
     * Inside a module, entries without a section come first, then the sections, then position.
     */
    @SuppressWarnings("unchecked")
    private static String[] sortKey(Map<String, Object> entry, Map<List<Object>, Integer> starts) {
        List<Map<String, String>> path = (List<Map<String, String>>) entry.get("path");
        String section = (String) entry.get("section");
        return new String[] {
                path.isEmpty() ? "" : path.get(0).get("code"),
                path.size() < 2 ? "" : path.get(1).get("code"),
                section == null ? "" : ordered(starts.get(sectionOf(entry))),
                section == null ? "" : section,
                ordered((Integer) entry.get("position"))};
    }

    /** A number as text that sorts like the number, negative ones too. */
    private static String ordered(int number) {
        return "%011d".formatted(number + 3_000_000_000L);
    }
}
