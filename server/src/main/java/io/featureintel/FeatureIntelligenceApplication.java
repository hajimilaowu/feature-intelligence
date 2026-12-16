package io.featureintel;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FeatureIntelligenceApplication {

    public static void main(String[] args) {
        if (LocalMode.requested(args)) {
            LocalMode.apply(LocalMode.start(java.nio.file.Path.of(System.getProperty("user.home"), ".feature-intelligence")));
            args = LocalMode.withoutFlag(args);
        }
        SpringApplication.run(FeatureIntelligenceApplication.class, args);
    }
}
