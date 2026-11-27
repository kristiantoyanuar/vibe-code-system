package dev.superengineer.platform;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The files of a new service: it compiles and starts, and whatever is not written yet says so when called. */
final class ServiceShell {

    private ServiceShell() {}

    static Map<String, String> files(String name, List<String> actions) {
        String type = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        StringBuilder beans = new StringBuilder();
        StringBuilder methods = new StringBuilder();
        for (String action : actions) {
            String method = Character.toLowerCase(action.charAt(0)) + action.substring(1);
            beans.append("""

                        @Bean("%1$s")
                        Action %2$sAction(%3$sService service) {
                            return service::%2$s;
                        }
                    """.formatted(action, method, type));
            methods.append("""

                        /** The process action %1$s. */
                        @Transactional
                        public void %2$s(String runId) {
                            throw new UnsupportedOperationException("%1$s is not written yet");
                        }
                    """.formatted(action, method));
        }

        Map<String, String> files = new LinkedHashMap<>();
        files.put("README.md", """
                # %s

                ## What it does
                Not written yet.

                ## Requirements
                Requirement codes this service implements.

                ## APIs
                Each address under /api/s/%s, what it takes and what it answers.

                ## Process actions
                %s

                ## Tables
                Tables it reads and writes.
                """.formatted(name, name, actions.isEmpty() ? "None." : "- " + String.join("\n- ", actions)));
        files.put("ServiceConfig.java", """
                package service.%s;

                %simport org.springframework.context.annotation.Configuration;

                /** Wiring. Process actions are beans of type Action, named after the action. */
                @Configuration
                public class ServiceConfig {
                %s}
                """.formatted(name, actions.isEmpty() ? ""
                : "import dev.superengineer.api.Action;\nimport org.springframework.context.annotation.Bean;\n", beans));
        files.put(type + "Api.java", """
                package service.%1$s;

                import org.springframework.web.bind.annotation.RestController;

                /**
                 * REST. Addresses here are under /api/s/%1$s, so @GetMapping("/x") is /api/s/%1$s/x. Every request has a
                 * signed-in user: inject dev.superengineer.api.Users and check current().roles() before acting.
                 */
                @RestController
                public class %2$sApi {

                    private final %2$sService service;

                    %2$sApi(%2$sService service) {
                        this.service = service;
                    }

                    // Add endpoints here.
                }
                """.formatted(name, type));
        files.put(type + "Service.java", """
                package service.%1$s;

                import org.springframework.jdbc.core.JdbcTemplate;
                import org.springframework.stereotype.Service;
                %4$s
                /** Business logic. The application's tables are in schema app: write app.<table>. */
                @Service
                public class %2$sService {

                    private final JdbcTemplate jdbc;

                    %2$sService(JdbcTemplate jdbc) {
                        this.jdbc = jdbc;
                    }
                %3$s}
                """.formatted(name, type, methods,
                actions.isEmpty() ? "" : "import org.springframework.transaction.annotation.Transactional;\n"));
        return files;
    }
}
