package io.featureintel.support;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.io.UncheckedIOException;

/** One real PostgreSQL per test JVM (no Docker needed). Set FI_TEST_DB_URL to use an external database instead. */
public final class EmbeddedDatabase {

    private static EmbeddedPostgres postgres;

    private EmbeddedDatabase() {
    }

    public static synchronized String jdbcUrl() {
        String external = System.getenv("FI_TEST_DB_URL");
        if (external != null && !external.isBlank()) {
            return external;
        }
        if (postgres == null) {
            try {
                postgres = EmbeddedPostgres.builder().start();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return postgres.getJdbcUrl("postgres", "postgres");
    }

    public static String user() {
        return System.getenv().getOrDefault("FI_TEST_DB_USER", "postgres");
    }

    public static String password() {
        return System.getenv().getOrDefault("FI_TEST_DB_PASSWORD", "postgres");
    }
}
