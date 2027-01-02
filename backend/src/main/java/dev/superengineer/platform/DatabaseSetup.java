package dev.superengineer.platform;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

/**
 * Sets up the database logins before anything else connects, on every start. Named in META-INF/spring.factories.
 *
 * <ul>
 * <li>The superuser (spring.flyway.user) is used here and by the platform migrations only.
 * <li>{@code app_runtime} is what the running application and the engine use. Not a superuser, and not the owner
 * of the platform's tables, so it cannot switch their protecting triggers off.
 * <li>{@code app_builder} runs the application's migrations. It owns the schema {@code app} and may touch nothing
 * of the platform except adding to the migration record.
 * </ul>
 */
class DatabaseSetup implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    /** jBPM's own tables. KIE Flyway changes them as app_runtime, so it must own them. */
    private static final List<String> ENGINE_TABLES = List.of("process_instances", "correlation_instances",
            "business_key_mapping", "event_types", "kie_flyway_history_runtime_persistence");

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        Environment environment = event.getEnvironment();
        run(environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.flyway.user"),
                environment.getProperty("spring.flyway.password", ""));
        passwords(environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.flyway.user"),
                environment.getProperty("spring.flyway.password", ""),
                environment.getProperty("spring.datasource.password", ""),
                environment.getProperty("db.builder.password", ""));
    }

    /**
     * Gives the two logins the passwords the application was started with, at every start, so that changing one is a
     * restart. With none (a developer's machine, the checks) the logins are left as they are.
     */
    private static void passwords(String url, String user, String password, String runtime, String builder) {
        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            // ALTER ROLE takes no parameters, so the text is quoted by the server's own rule.
            for (var login : java.util.Map.of("app_runtime", runtime, "app_builder", builder).entrySet()) {
                if (!login.getValue().isEmpty()) {
                    statement.execute("alter role " + login.getKey() + " password '"
                            + login.getValue().replace("'", "''") + "'");
                }
            }
        } catch (SQLException e) {
            // The message can hold the statement, and the statement holds the password.
            throw new IllegalStateException("The database passwords could not be set (" + e.getSQLState() + ")");
        }
    }

    /**
     * The whole set-up on one database. At start it is the platform database; an import runs it on the copy it has
     * restored, before that copy is swapped in, so that a failure changes nothing. Safe to run again.
     */
    static void run(String url, String user, String password) {
        try (Connection connection = DriverManager.getConnection(url, user, password);
                Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (String role : List.of("app_runtime", "app_builder")) {
                statement.execute("""
                        do $$ begin
                            if not exists (select from pg_roles where rolname = '%1$s') then
                                create role %1$s login nosuperuser nocreatedb nocreaterole noreplication;
                            end if;
                        end $$""".formatted(role));
            }
            statement.execute("create schema if not exists app authorization app_builder");
            statement.execute("alter role app_builder set search_path = app");
            statement.execute("grant usage on schema app to app_runtime");
            statement.execute("alter default privileges for role app_builder in schema app "
                    + "grant select, insert, update, delete on tables to app_runtime");
            statement.execute("alter default privileges for role app_builder in schema app "
                    + "grant usage, select on sequences to app_runtime");

            statement.execute("grant usage, create on schema public to app_runtime");
            statement.execute("grant select, insert, update, delete on all tables in schema public to app_runtime");
            statement.execute("grant usage, select on all sequences in schema public to app_runtime");
            // For tables that later platform migrations create.
            statement.execute("alter default privileges in schema public "
                    + "grant select, insert, update, delete on tables to app_runtime");
            statement.execute("alter default privileges in schema public grant usage, select on sequences to app_runtime");
            for (String table : ENGINE_TABLES) {
                statement.execute("alter table if exists public." + table + " owner to app_runtime");
            }
            // The grants above are too wide for these. On the very first start their migrations do the same.
            statement.execute("""
                    do $$ begin
                        if to_regclass('public.platform_schema_history') is not null then
                            revoke insert, update, delete on public.platform_schema_history from app_runtime;
                        end if;
                        if to_regclass('public.adm_migration') is not null then
                            revoke insert, update, delete on public.adm_migration from app_runtime;
                        end if;
                        if to_regclass('public.adm_implementation') is not null then
                            revoke delete on public.adm_implementation, public.adm_completion from app_runtime;
                        end if;
                        if to_regclass('public.sec_user') is not null then
                            revoke delete on public.sec_user from app_runtime;
                        end if;
                        if to_regclass('public.adm_service_version') is not null then
                            revoke update, delete on public.adm_service_version from app_runtime;
                        end if;
                        if to_regclass('public.adm_screen_version') is not null then
                            revoke update, delete on public.adm_screen_version from app_runtime;
                        end if;
                        if to_regclass('public.adm_test_run') is not null then
                            revoke update, delete on public.adm_test_run, public.adm_test_result from app_runtime;
                        end if;
                        if to_regclass('public.sec_user_event') is not null then
                            revoke update, delete on public.sec_user_event from app_runtime;
                        end if;
                        if to_regclass('public.adm_mcp_event') is not null then
                            revoke update, delete on public.adm_mcp_event from app_runtime;
                        end if;
                        if to_regclass('public.adm_test_case') is not null then
                            revoke update, delete on public.adm_test_case, public.adm_test_case_revision,
                                public.adm_test_scan, public.adm_test_scan_case from app_runtime;
                        end if;
                        if to_regclass('public.adm_test_suite_revision') is not null then
                            revoke update, delete on public.adm_test_suite_revision, public.adm_test_batch_run
                                from app_runtime;
                        end if;
                        if to_regclass('public.adm_document_revision') is not null then
                            revoke update, delete on public.adm_document_revision, public.adm_document from app_runtime;
                        end if;
                        if to_regclass('public.adm_document_image') is not null then
                            revoke update, delete on public.adm_document_image from app_runtime;
                        end if;
                        if to_regclass('public.adm_doc_page_version') is not null then
                            revoke update, delete on public.adm_doc_page_version from app_runtime;
                        end if;
                        if to_regclass('public.adm_appearance_version') is not null then
                            revoke update, delete on public.adm_appearance_version from app_runtime;
                        end if;
                        if to_regclass('public.adm_appearance_image') is not null then
                            revoke update, delete on public.adm_appearance_image from app_runtime;
                        end if;
                        if to_regclass('public.adm_mail_settings_version') is not null then
                            revoke update, delete on public.adm_mail_settings_version,
                                public.adm_mail_template_version from app_runtime;
                        end if;
                    end $$""");

            // Inside a function PostgreSQL refuses commit, rollback and savepoints, so a migration cannot
            // keep part of its changes. It runs with the caller's rights and gives no others.
            statement.execute("create or replace function public.run_migration(script text) returns void "
                    + "language plpgsql as 'begin execute script; end'");
            connection.commit();
        } catch (SQLException e) {
            throw new IllegalStateException("The database logins could not be set up: " + e.getMessage(), e);
        }
    }
}
