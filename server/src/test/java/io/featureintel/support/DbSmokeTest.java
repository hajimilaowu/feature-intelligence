package io.featureintel.support;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

class DbSmokeTest extends IntegrationTest {

    @Autowired
    JdbcClient jdbc;

    @Test
    void migrationsApplied() {
        assertThat(jdbc.sql("select count(*) from flyway_schema_history where success").query(Integer.class).single()).isGreaterThan(0);
    }
}
