package module.gl;

import dev.superengineer.platform.Api;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The test module. VERSION is replaced before compiling. */
@Configuration
public class Config {

    static final int VERSION = __VERSION__;

    @Bean
    Journals journals(JdbcTemplate jdbc, Api.Processes processes) {
        return new Journals(jdbc, processes);
    }

    @Bean
    Rates rates(Environment environment) {
        return new Rates(environment.getRequiredProperty("experiment.rates"));
    }

    @Bean("PostJournal")
    Api.Action post(JdbcTemplate jdbc) {
        return runId -> jdbc.update("update exp_journal set status = 'posted', posted_by = ? where run_id = ?",
                VERSION, runId);
    }

    @Bean("ReturnToDraft")
    Api.Action giveBack(JdbcTemplate jdbc) {
        return runId -> jdbc.update("update exp_journal set status = 'draft' where run_id = ?", runId);
    }

    public record NewJournal(String memo) {}

    /** A service with real transactions, made by Spring as a proxy inside the module. */
    public static class Journals {
        private final JdbcTemplate jdbc;
        private final Api.Processes processes;

        Journals(JdbcTemplate jdbc, Api.Processes processes) {
            this.jdbc = jdbc;
            this.processes = processes;
        }

        int version() {
            return VERSION;
        }

        @Transactional
        public int submit(NewJournal journal) {
            String run = processes.start(Map.of("amount", new java.math.BigDecimal("100.05")));
            return jdbc.queryForObject("insert into exp_journal (memo, status, run_id) values (?, 'waiting', ?) "
                    + "returning id", Integer.class, journal.memo(), run);
        }

        @Transactional
        public void approve(int id, boolean fail) {
            String run = jdbc.queryForObject("select run_id from exp_journal where id = ? and status = 'waiting' "
                    + "for update", String.class, id);
            processes.complete(run, Map.of("decision", "approved", "secondNeeded", false));
            if (fail) {
                throw new IllegalStateException("failing after posting, on purpose");
            }
        }
    }

    /** A stand-in for an external system connector. Spring closes the client with the module. */
    public static class Rates implements AutoCloseable {
        private final HttpClient http = HttpClient.newHttpClient();
        private final String address;

        Rates(String address) {
            this.address = address;
        }

        String rate() throws Exception {
            return http.send(HttpRequest.newBuilder(URI.create(address)).build(),
                    HttpResponse.BodyHandlers.ofString()).body();
        }

        @Override
        public void close() {
            http.close();
        }
    }

    @RestController
    @RequestMapping("/gl")
    public static class Web {
        private final Journals journals;
        private final Rates rates;

        Web(Journals journals, Rates rates) {
            this.journals = journals;
            this.rates = rates;
        }

        @GetMapping("/version")
        Map<String, Integer> version(@RequestParam(defaultValue = "0") int sleep) throws InterruptedException {
            Thread.sleep(sleep);
            Map<String, Integer> versions = new LinkedHashMap<>();
            versions.put("controller", VERSION);
            versions.put("service", journals.version());
            return versions;
        }

        @PostMapping("/journals")
        Map<String, Integer> submit(@RequestBody NewJournal journal) {
            return Map.of("id", journals.submit(journal), "version", VERSION);
        }

        @PostMapping("/journals/{id}/approve")
        Map<String, Integer> approve(@PathVariable int id, @RequestParam(defaultValue = "false") boolean fail,
                @RequestParam(defaultValue = "0") int sleep) throws InterruptedException {
            Thread.sleep(sleep);
            journals.approve(id, fail);
            return Map.of("version", VERSION);
        }

        @GetMapping("/rate")
        Map<String, Object> rate() throws Exception {
            return Map.of("rate", rates.rate(), "version", VERSION);
        }

        @ExceptionHandler(IllegalStateException.class)
        ResponseEntity<String> failed(IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());
        }
    }

    __EXTRA__
}
