package dev.superengineer.platform;

import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** Services need a signed-in user, so the tests that call one need a token. */
final class TestUser {

    private TestUser() {}

    /** The token of a new session for the user "tester", made directly in the database. */
    static String token(ApplicationContext app) {
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        if (jdbc.queryForList("select 1 from sec_user where username = 'tester'").isEmpty()) {
            app.getBean(UserController.class).save(new UserController.UserChange("tester", "Tester", List.of(), null));
            jdbc.update("update sec_user set must_change_password = false where username = 'tester'");
        }
        return app.getBean(Sessions.class)
                .create(jdbc.queryForObject("select id from sec_user where username = 'tester'", Long.class));
    }
}
