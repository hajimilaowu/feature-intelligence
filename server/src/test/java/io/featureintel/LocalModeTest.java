package io.featureintel;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LocalModeTest {

    @Test
    void theFlagIsRecognisedAndNotPassedOnToSpring() {
        assertThat(LocalMode.requested(new String[]{"--local"})).isTrue();
        assertThat(LocalMode.withoutFlag(new String[]{"--local", "--server.port=9090"})).containsExactly("--server.port=9090");
    }

    @Test
    void localDefaultsKeepEverythingOnThisComputer() {
        Map<String, String> d = LocalMode.defaults("jdbc:postgresql://localhost:54329/postgres", Path.of("/home/me/.feature-intelligence"));
        assertThat(d).containsEntry("server.address", "127.0.0.1").containsEntry("FI_LOGIN", "off")
                .containsEntry("FI_LOCAL", "true").containsEntry("FI_GIT_AUTO_FETCH", "true")
                .containsEntry("FI_INGEST_AUTH", "off").containsEntry("FI_DB_URL", "jdbc:postgresql://localhost:54329/postgres");
        assertThat(d.get("FI_GIT_WORKSPACE")).endsWith("work");
    }
}
