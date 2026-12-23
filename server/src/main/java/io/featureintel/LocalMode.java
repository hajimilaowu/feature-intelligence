package io.featureintel;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * "java -jar feature-intelligence.jar --local": one person on their own computer, no Docker and no database to
 * install. PostgreSQL runs from the binaries bundled in the jar (standalone build), keeps its data under
 * ~/.feature-intelligence, and the app listens on 127.0.0.1 only, without sign-in or API tokens.
 * Anything set explicitly (environment variable or -D option) still wins.
 */
final class LocalMode {

    static final String FLAG = "--local";
    static final int DB_PORT = 54329;

    private LocalMode() {
    }

    static boolean requested(String[] args) {
        return Arrays.asList(args).contains(FLAG) || "true".equalsIgnoreCase(System.getenv("FI_LOCAL"));
    }

    static String[] withoutFlag(String[] args) {
        return Arrays.stream(args).filter(a -> !a.equals(FLAG)).toArray(String[]::new);
    }

    /** Starts the bundled PostgreSQL and returns the settings that point the app at it. */
    static Map<String, String> start(Path home) {
        try {
            Path data = home.resolve("pgdata");
            // Keep the unpacked PostgreSQL next to its data: the temp folder gets cleaned up while it is in use.
            if (System.getProperty("ot.epg.working-dir") == null) {
                System.setProperty("ot.epg.working-dir", home.resolve("postgres").toString());
            }
            Files.createDirectories(home);
            EmbeddedPostgres postgres = EmbeddedPostgres.builder()
                    .setDataDirectory(data)
                    .setCleanDataDirectory(false)
                    .setPort(DB_PORT)
                    // UTF-8 whatever the computer's locale (a Chinese Windows would otherwise pick GBK)
                    .setLocaleConfig("encoding", "UTF8")
                    .setLocaleConfig("locale", "C")
                    .setRegisterShutdownHook(true)
                    .start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    postgres.close();
                } catch (IOException ignored) {
                    // the process is ending anyway
                }
            }, "fi-local-db-stop"));
            return defaults(postgres.getJdbcUrl("postgres", "postgres"), home);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not start the bundled PostgreSQL in " + home
                    + " (is another copy already running?)", e);
        } catch (IllegalStateException e) {
            if (String.valueOf(e.getMessage()).contains("Missing embedded postgres binaries")) {
                throw new IllegalStateException("This jar has no PostgreSQL inside; build it with "
                        + "mvn -Pwith-web,standalone package, or run without --local and set FI_DB_URL", e);
            }
            throw new IllegalStateException("The bundled PostgreSQL could not start with its data in " + home
                    + "; its own messages are above", e);
        }
    }

    /** Keys are the documented FI_* settings (application.yml reads them as placeholders) and server.address. */
    static Map<String, String> defaults(String jdbcUrl, Path home) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("FI_DB_URL", jdbcUrl);
        p.put("FI_DB_USER", "postgres");
        p.put("FI_DB_PASSWORD", "postgres");
        p.put("FI_LOGIN", "off");
        p.put("FI_INGEST_AUTH", "off");
        p.put("FI_SCAN_INTERVAL", "2m");
        p.put("FI_GIT_WORKSPACE", home.resolve("work").toString());
        p.put("FI_GIT_AUTO_FETCH", "true");
        p.put("FI_LOCAL", "true");
        p.put("server.address", "127.0.0.1");
        return p;
    }

    /** Sets each default unless the person configured it already, as an environment variable or a -D option. */
    static void apply(Map<String, String> defaults) {
        defaults.forEach((key, value) -> {
            String env = key.toUpperCase(java.util.Locale.ROOT).replace('.', '_');
            if (System.getProperty(key) == null && System.getenv(env) == null) {
                System.setProperty(key, value);
            }
        });
    }
}
