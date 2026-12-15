package io.featureintel.feature;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;
import java.util.Locale;

/**
 * How features are found without anyone maintaining them.
 *
 * @param keyPrefixes ticket prefixes whose ids in commit messages on the shared branch become features, e.g. HR, PAY.
 *                    Empty: the prefixes of features the project already has (from branch names or added by hand).
 */
@ConfigurationProperties("fi.features")
public record FeatureProperties(List<String> keyPrefixes) {

    public FeatureProperties {
        keyPrefixes = keyPrefixes == null ? List.of() : keyPrefixes.stream().map(String::trim).filter(p -> !p.isEmpty())
                .map(p -> p.toUpperCase(Locale.ROOT)).distinct().toList();
    }
}
