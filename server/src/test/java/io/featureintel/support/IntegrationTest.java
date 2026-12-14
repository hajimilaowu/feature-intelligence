package io.featureintel.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base class for tests that need the full application context and a real PostgreSQL. */
@SpringBootTest
public abstract class IntegrationTest {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", EmbeddedDatabase::jdbcUrl);
        registry.add("spring.datasource.username", EmbeddedDatabase::user);
        registry.add("spring.datasource.password", EmbeddedDatabase::password);
    }
}
