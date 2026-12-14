package io.featureintel.demo;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;

/**
 * @param enabled          expose the demo bootstrap endpoint
 * @param bootstrapOnStart generate and scan the demo project when the application starts (if missing)
 * @param directory        where demo git repositories are generated
 */
@ConfigurationProperties("fi.demo")
public record DemoProperties(boolean enabled, boolean bootstrapOnStart, Path directory) {

    public DemoProperties {
        if (directory == null) {
            directory = Path.of(System.getProperty("java.io.tmpdir"), "feature-intelligence-demo");
        }
    }
}
