package dev.superengineer.platform;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Self-checking test of the application on a PostgreSQL that asks every login for its password, given to it as the
 * installer does (DB_..._PASSWORD in the environment): see box/check.sh, which runs it with {@code first} and then
 * {@code restarted} against the same database.
 *
 * Not covered: the installer (the passwords it makes and its pg_hba.conf block).
 */
final class PasswordCheck {

    private static int checked;
    private static int failed;

    public static void main(String[] args) {
        try {
            String url = args[1];
            ConfigurableApplicationContext app = new SpringApplication(PlatformApplication.class)
                    .run("--server.port=0", "--spring.datasource.url=" + url);
            check(app.getBean(JdbcTemplate.class).queryForObject("select current_user", String.class)
                    .equals("app_runtime"), "the application runs as app_runtime");
            check(app.getBean(Migrations.class).schema() != null, "migrations log in as app_builder");
            for (String[] login : new String[][] {{"app_runtime", "DB_RUNTIME_PASSWORD"},
                    {"app_builder", "DB_BUILDER_PASSWORD"}, {"platform", "DB_PLATFORM_PASSWORD"}}) {
                check(!logsIn(url, login[0], ""), login[0] + " is refused without a password");
                check(!logsIn(url, login[0], "wrong"), login[0] + " is refused with a wrong one");
                check(logsIn(url, login[0], System.getenv(login[1])), login[0] + " logs in with its own");
            }
            ProcessBuilder child = ChildProcess.of(java.util.List.of("true"));
            check(child.environment().keySet().stream().noneMatch(n -> n.startsWith("DB_")),
                    "a started program does not get the passwords");
            app.close();
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(2);
        }
        System.out.println(checked + " checks, " + failed + " failed");
        System.exit(failed == 0 ? 0 : 1);
    }

    private static boolean logsIn(String url, String user, String password) {
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    private static void check(boolean ok, String what) {
        checked++;
        if (!ok) {
            failed++;
            System.out.println("FAILED " + what);
        }
    }
}
