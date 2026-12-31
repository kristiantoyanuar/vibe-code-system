package dev.superengineer.platform;

import static dev.superengineer.platform.ApiErrors.notFound;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.superengineer.api.TestContext;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The catalog of test cases (docs/quality-management-plan.md, section 1). Deployed versions are read into it when it
 * is asked for, each once. Finding Java tests compiles the files and reads the method names: no test code runs.
 */
@Component
class TestCatalog {

    /** One test as a set of files holds it. */
    record Found(String kind, String locator, String name, String fingerprint, List<String> proves) {}

    /**
     * The cases that run now, each with its latest revision in the live version and its latest result. A result made
     * with a scenario typed into the call is left out. Status: passed only on the live version's files.
     */
    private static final String CASES = """
            with subjects as (
                select 'service' as subject_kind, name, live_version from adm_service
                union all select 'screen', name, live_version from adm_screen),
            latest as (
                select distinct on (subject_kind, subject, t.name, t.kind)
                       case when r.screen is null then 'service' else 'screen' end as subject_kind,
                       coalesce(r.service, r.screen) as subject,
                       t.name, t.kind, t.outcome, t.message, t.run_id, r.created_at, r.files_hash, r.source,
                       t.proves
                from adm_test_result t join adm_test_run r on r.id = t.run_id
                where not t.adhoc and t.run_id not in (select run_id from adm_test_batch_run where not on_live)
                order by subject_kind, subject, t.name, t.kind, t.run_id desc, t.seq desc)
            select c.id, c.subject_kind, c.subject, c.kind, c.locator, v.name, v.revision,
                   to_jsonb(v.proves)::text as proves, to_jsonb(coalesce(l.proves, '{}'))::text as proved,
                   s.live_version, l.run_id, l.created_at::text as run_at, l.source, l.outcome, l.message,
                   case when l.run_id is null or l.outcome = 'skipped' then 'notrun'
                        when l.files_hash <> n.files_hash then 'stale'
                        when l.outcome = 'passed' then 'passed' else 'failed' end as status
            from subjects s
            join adm_test_scan n on n.subject_kind = s.subject_kind and n.subject = s.name and n.version = s.live_version
            join adm_test_scan_case nc on nc.subject_kind = n.subject_kind and nc.subject = n.subject
                 and nc.version = n.version
            join adm_test_case c on c.id = nc.case_id
            join adm_test_case_revision v on v.case_id = nc.case_id and v.revision = nc.revision
            left join latest l on l.subject_kind = c.subject_kind and l.subject = c.subject and l.kind = c.kind
                 and l.name = v.name""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final ServiceTester tester;
    private final ScreenTester screens;
    private final ServiceCompiler compiler;
    private final ObjectMapper json = new ObjectMapper();

    TestCatalog(JdbcTemplate jdbc, PlatformTransactionManager transactions, ServiceTester tester, ScreenTester screens,
            ServiceCompiler compiler) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.tester = tester;
        this.screens = screens;
        this.compiler = compiler;
    }

    /** Reads every deployed version that has not been read yet, oldest first. */
    synchronized void sync() {
        for (Map<String, Object> row : jdbc.queryForList("""
                select v.service as subject, v.version, v.files::text as files from adm_service_version v
                where not exists (select 1 from adm_test_scan n
                    where n.subject_kind = 'service' and n.subject = v.service and n.version = v.version)
                order by v.service, v.version""")) {
            String name = (String) row.get("subject");
            Map<String, String> files = ServiceHost.files((String) row.get("files"));
            List<Found> found = new ArrayList<>();
            String error = null;
            for (Map<String, Object> entry : tester.catalog(files)) {
                @SuppressWarnings("unchecked")
                List<String> proves = (List<String>) entry.get("proves");
                String file = (String) entry.get("file");
                found.add(new Found("scenario", file, (String) entry.get("test"), sha(files.get(file)), proves));
            }
            try {
                found.addAll(javaTests(name, files));
            } catch (RuntimeException | LinkageError e) {
                error = "the Java tests could not be found: " + e.getMessage();
            }
            record("service", name, (Integer) row.get("version"), ServiceTester.hash(files), error, found);
        }
        for (Map<String, Object> row : jdbc.queryForList("""
                select v.screen as subject, v.version, v.files_hash, v.scenarios::text as scenarios
                from adm_screen_version v
                where not exists (select 1 from adm_test_scan n
                    where n.subject_kind = 'screen' and n.subject = v.screen and n.version = v.version)
                order by v.screen, v.version""")) {
            List<Found> found = new ArrayList<>();
            screens.stored((String) row.get("scenarios")).forEach((test, text) -> {
                List<String> proves = new ArrayList<>();
                try {
                    json.readTree(text).path("proves").forEach(code -> proves.add(code.asText()));
                } catch (JsonProcessingException e) {
                    // Unreadable: it cannot be run either, and the gate says so.
                }
                found.add(new Found("scenario", test, test, sha(text), proves));
            });
            record("screen", (String) row.get("subject"), (Integer) row.get("version"),
                    (String) row.get("files_hash"), null, found);
        }
    }

    private List<Found> javaTests(String service, Map<String, String> files) {
        List<String> tests = files.keySet().stream().filter(ServiceHost::isTest).sorted().toList();
        if (tests.isEmpty()) {
            return List.of();
        }
        Path out = null;
        try {
            out = Files.createTempDirectory("catalog-" + service + "-");
            compiler.compile(service, files, out);
            List<Found> found = new ArrayList<>();
            try (URLClassLoader loader = new URLClassLoader(new URL[] {out.toUri().toURL()}, getClass().getClassLoader())) {
                for (String file : tests) {
                    String base = file.substring(0, file.length() - ".java".length());
                    Class<?> type = Class.forName("service." + service + "." + base, false, loader);
                    Arrays.stream(type.getMethods())
                            .filter(m -> m.getName().startsWith("test") && m.getParameterCount() == 1
                                    && m.getParameterTypes()[0] == TestContext.class)
                            .sorted(Comparator.comparing(java.lang.reflect.Method::getName))
                            .forEach(m -> found.add(new Found("java", base + "." + m.getName(), base + "." + m.getName(),
                                    sha(files.get(file)), List.of())));
                }
            }
            return found;
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException(e.toString(), e);
        } finally {
            delete(out);
        }
    }

    private static void delete(Path directory) {
        if (directory == null) {
            return;
        }
        try (Stream<Path> made = Files.walk(directory)) {
            made.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException e) {
            // A leftover in the temporary directory harms nothing.
        }
    }

    private void record(String kind, String subject, int version, String hash, String error, List<Found> found) {
        transaction.executeWithoutResult(status -> {
            jdbc.update("insert into adm_test_scan (subject_kind, subject, version, files_hash, error) "
                    + "values (?, ?, ?, ?, ?)", kind, subject, version, hash, error);
            for (Found test : found) {
                jdbc.update("insert into adm_test_case (subject_kind, subject, kind, locator) values (?, ?, ?, ?) "
                        + "on conflict do nothing", kind, subject, test.kind(), test.locator());
                long id = jdbc.queryForObject("select id from adm_test_case where subject_kind = ? and subject = ? "
                        + "and kind = ? and locator = ?", Long.class, kind, subject, test.kind(), test.locator());
                Map<String, Object> last = jdbc.queryForList("select revision, fingerprint, name from "
                        + "adm_test_case_revision where case_id = ? order by revision desc limit 1", id)
                        .stream().findFirst().orElse(null);
                int revision = last == null ? 0 : (Integer) last.get("revision");
                if (last == null || !test.fingerprint().equals(last.get("fingerprint"))
                        || !test.name().equals(last.get("name"))) {
                    revision++;
                    jdbc.update("""
                            insert into adm_test_case_revision (case_id, revision, name, fingerprint, proves,
                                                                requirement_versions, artifact_version)
                            values (?, ?, ?, ?, ?::text[],
                                    coalesce((select jsonb_object_agg(code, version) from req_item_current
                                              where code = any(?::text[])), '{}'::jsonb), ?)""",
                            id, revision, test.name(), test.fingerprint(), array(test.proves()), array(test.proves()),
                            version);
                }
                jdbc.update("insert into adm_test_scan_case (subject_kind, subject, version, case_id, revision) "
                        + "values (?, ?, ?, ?, ?) on conflict do nothing", kind, subject, version, id, revision);
            }
        });
    }

    /** The cases of what runs now. A Java test names its codes only when it runs: those of the latest result count. */
    List<Map<String, Object>> cases() {
        sync();
        List<Map<String, Object>> cases = jdbc.queryForList(CASES + " order by c.subject_kind, c.subject, v.name");
        for (Map<String, Object> row : cases) {
            List<Object> proves = new ArrayList<>(list((String) row.get("proves")));
            for (Object code : list((String) row.remove("proved"))) {
                if (!proves.contains(code)) {
                    proves.add(code);
                }
            }
            row.put("proves", proves);
        }
        return cases;
    }

    /** One case with its revisions and latest results, newest first. */
    Map<String, Object> one(long id) {
        sync();
        Map<String, Object> answer = new LinkedHashMap<>(jdbc.queryForList(
                        "select id, subject_kind, subject, kind, locator from adm_test_case where id = ?", id)
                .stream().findFirst().orElseThrow(() -> notFound("no test case " + id)));
        answer.put("current", cases().stream().filter(c -> ((Number) c.get("id")).longValue() == id).findFirst()
                .orElse(null));
        List<Map<String, Object>> revisions = jdbc.queryForList("""
                select revision, name, fingerprint, to_jsonb(proves)::text as proves,
                       requirement_versions::text as "requirementVersions", artifact_version as "artifactVersion",
                       created_at::text as created_at
                from adm_test_case_revision where case_id = ? order by revision desc""", id);
        revisions.forEach(r -> {
            r.put("proves", list((String) r.get("proves")));
            r.put("requirementVersions", value((String) r.get("requirementVersions")));
        });
        answer.put("revisions", revisions);
        // revision is null where the run's files are not those of any catalogued version: it cannot be verified.
        answer.put("results", jdbc.queryForList("""
                select t.run_id, t.outcome, t.message, t.adhoc, r.source, r.created_at::text as run_at,
                       r.version as run_version,
                       (select max(nc.revision) from adm_test_scan n join adm_test_scan_case nc
                            on nc.subject_kind = n.subject_kind and nc.subject = n.subject and nc.version = n.version
                        where nc.case_id = c.id and n.files_hash = r.files_hash and not t.adhoc) as revision
                from adm_test_case c
                join adm_test_case_revision latest on latest.case_id = c.id
                     and latest.revision = (select max(revision) from adm_test_case_revision where case_id = c.id)
                join adm_test_result t on t.name = latest.name and t.kind = c.kind
                join adm_test_run r on r.id = t.run_id
                     and ((c.subject_kind = 'service' and r.service = c.subject)
                          or (c.subject_kind = 'screen' and r.screen = c.subject))
                where c.id = ? order by t.run_id desc limit 30""", id));
        return answer;
    }

    /** Deployed versions whose tests could not be found: an error, not an empty catalog. */
    List<Map<String, Object>> errors() {
        return jdbc.queryForList("""
                select n.subject_kind, n.subject, n.version, n.error from adm_test_scan n
                join adm_service s on n.subject_kind = 'service' and s.name = n.subject and s.live_version = n.version
                where n.error is not null order by n.subject""");
    }

    private Object value(String text) {
        try {
            return text == null ? null : json.readValue(text, Object.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<?> list(String text) {
        Object read = value(text);
        return read == null ? List.of() : (List<?>) read;
    }

    static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String array(List<String> codes) {
        return "{" + String.join(",", codes.stream()
                .map(code -> "\"" + code.replace("\\", "\\\\").replace("\"", "\\\"") + "\"").toList()) + "}";
    }
}
