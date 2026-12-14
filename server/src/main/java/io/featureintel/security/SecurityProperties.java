package io.featureintel.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param ingestAuth  REQUIRED: hook and webhook endpoints need an API token; OFF: open (local demos only)
 * @param adminToken  secret that lets an administrator create and revoke API tokens; when empty, token
 *                    administration is disabled
 */
@ConfigurationProperties("fi.security")
public record SecurityProperties(IngestAuth ingestAuth, String adminToken) {

    public enum IngestAuth { REQUIRED, OFF }

    public SecurityProperties {
        if (ingestAuth == null) {
            ingestAuth = IngestAuth.REQUIRED;
        }
        if (adminToken != null && adminToken.isBlank()) {
            adminToken = null;
        }
    }
}
