package io.featureintel.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param ingestAuth          REQUIRED: hook and webhook endpoints need an API token; OFF: open (local demos only)
 * @param adminToken          secret that lets an administrator create and revoke API tokens; when empty, token
 *                            administration is disabled
 * @param login               how people sign in to the web UI and API: OIDC, OFF (anyone can pick who they are, for
 *                            demos) or AUTO (OIDC when an issuer is configured, otherwise OFF)
 * @param oidc                the OpenID Connect provider (Keycloak, Authentik, Azure AD, Okta, GitLab, ...)
 * @param githubWebhookSecret the secret set on GitHub webhooks; when set, a valid {@code X-Hub-Signature-256} is
 *                            accepted on webhook endpoints instead of an API token
 * @param personalTokens      OPTIONAL: AI-tool requests act as the token's owner when it has one, otherwise as the git
 *                            email the client sends; REQUIRED: acting for a person (handling notifications, writing
 *                            progress or requirement changes) needs a personal token
 */
@ConfigurationProperties("fi.security")
public record SecurityProperties(IngestAuth ingestAuth, String adminToken, Login login, Oidc oidc,
                                 String githubWebhookSecret, PersonalTokens personalTokens) {

    public enum PersonalTokens { OPTIONAL, REQUIRED }

    public enum IngestAuth { REQUIRED, OFF }

    public enum Login { AUTO, OIDC, OFF }

    /**
     * @param issuerUri    the provider's issuer; its discovery document is read at start-up
     * @param clientId     the client registered for Feature Intelligence (redirect URI
     *                     {@code {baseUrl}/login/oauth2/code/oidc})
     * @param clientSecret its secret
     * @param emailClaim   claim holding the person's email, matched against commit emails (default {@code email})
     */
    public record Oidc(String issuerUri, String clientId, String clientSecret, String emailClaim) {
        public Oidc {
            issuerUri = blankToNull(issuerUri);
            clientId = blankToNull(clientId);
            clientSecret = blankToNull(clientSecret);
            emailClaim = emailClaim == null || emailClaim.isBlank() ? "email" : emailClaim;
        }
    }

    public SecurityProperties {
        if (ingestAuth == null) {
            ingestAuth = IngestAuth.REQUIRED;
        }
        adminToken = blankToNull(adminToken);
        githubWebhookSecret = blankToNull(githubWebhookSecret);
        if (login == null) {
            login = Login.AUTO;
        }
        if (personalTokens == null) {
            personalTokens = PersonalTokens.OPTIONAL;
        }
        if (oidc == null) {
            oidc = new Oidc(null, null, null, null);
        }
    }

    /** Whether people must sign in. */
    public boolean loginRequired() {
        return effectiveLogin(login, oidc.issuerUri()) == Login.OIDC;
    }

    static Login effectiveLogin(Login login, String issuerUri) {
        return login == Login.AUTO ? (issuerUri == null || issuerUri.isBlank() ? Login.OFF : Login.OIDC) : login;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
