package dev.superengineer.platform;

/**
 * For every program the application starts (screen build, ssh, git, pg_dump): it does not get the database passwords
 * the application was started with. One that needs a password is given that one by name (PGPASSWORD).
 */
final class ChildProcess {

    private ChildProcess() {}

    static ProcessBuilder of(ProcessBuilder builder) {
        builder.environment().keySet().removeIf(name -> name.startsWith("DB_") && name.endsWith("_PASSWORD"));
        return builder;
    }

    static ProcessBuilder of(java.util.List<String> command) {
        return of(new ProcessBuilder(command));
    }
}
