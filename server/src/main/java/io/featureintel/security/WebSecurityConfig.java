package io.featureintel.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.RequestMatcher;

import static org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher.pathPattern;

/**
 * Sign-in for people. With login OFF (demos) every request is allowed, as before. With OIDC the web UI loads
 * without signing in and asks the user to sign in, while every {@code /api/**} call needs a signed-in session,
 * except the endpoints machines call (they check an API token or a webhook signature themselves), the token
 * administration (admin secret), the hook script download and {@code /api/v1/session}.
 */
@Configuration
class WebSecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(WebSecurityConfig.class);
    static final String REGISTRATION_ID = "oidc";

    private static final RequestMatcher[] MACHINE_ENDPOINTS = {
            pathPattern("/api/v1/harness/hooks"), pathPattern("/api/v1/harness/context"),
            pathPattern("/api/v1/harness/lookup"), pathPattern("/api/v1/harness/impacts"),
            pathPattern("/api/v1/harness/impacts/*"), pathPattern("/api/v1/harness/progress"),
            pathPattern("/api/v1/harness/requirement-changes"),
            pathPattern("/api/v1/webhooks/**"), pathPattern("/api/v1/admin/**")};

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityProperties properties,
                                            ObjectProvider<ClientRegistrationRepository> registrations) throws Exception {
        if (!properties.loginRequired()) {
            log.warn("People do not sign in (fi.security.login is OFF or no OIDC issuer is set): anyone who can reach "
                    + "this server can act as anyone. Configure FI_OIDC_ISSUER for shared installations.");
            return http.authorizeHttpRequests(a -> a.anyRequest().permitAll())
                    .csrf(AbstractHttpConfigurer::disable)
                    .build();
        }
        ClientRegistrationRepository repository = registrations.getObject();
        JsonAwareLogoutSuccessHandler logoutSuccess = new JsonAwareLogoutSuccessHandler(repository);
        return http
                .authorizeHttpRequests(a -> a
                        .requestMatchers(MACHINE_ENDPOINTS).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/session", "/api/v1/harness/fi-hook.py").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll())
                .csrf(c -> c.spa().ignoringRequestMatchers(MACHINE_ENDPOINTS))
                .oauth2Login(o -> o.clientRegistrationRepository(repository).defaultSuccessUrl("/", true)
                        .failureHandler(WebSecurityConfig::loginFailed))
                .logout(l -> l.logoutSuccessHandler(logoutSuccess))
                .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor((request, response, ex) -> {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/problem+json");
                    response.setCharacterEncoding("UTF-8");
                    response.getWriter().write("""
                            {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Sign in first."}""");
                }, pathPattern("/api/**")))
                .build();
    }

    /**
     * A failed company login (wrong client secret, clock skew, the identity provider unreachable, the person pressed
     * cancel) lands back on the app with a short reason instead of a framework error page; the details go to the log.
     */
    static void loginFailed(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex)
            throws java.io.IOException {
        String code = ex instanceof OAuth2AuthenticationException o && o.getError() != null ? o.getError().getErrorCode() : "failed";
        log.warn("Sign-in failed ({}): {}", code, ex.getMessage());
        String safe = code.replaceAll("[^A-Za-z0-9_.-]", "");
        response.sendRedirect(request.getContextPath() + "/?login_error=" + (safe.isEmpty() ? "failed" : safe));
    }

    @Bean
    @Conditional(OidcLoginCondition.class)
    ClientRegistrationRepository clientRegistrationRepository(SecurityProperties properties) {
        SecurityProperties.Oidc oidc = properties.oidc();
        if (oidc.clientId() == null) {
            throw new IllegalStateException("OIDC login needs FI_OIDC_CLIENT_ID (and usually FI_OIDC_CLIENT_SECRET)");
        }
        ClientRegistration registration = ClientRegistrations.fromIssuerLocation(oidc.issuerUri())
                .registrationId(REGISTRATION_ID)
                .clientId(oidc.clientId())
                .clientSecret(oidc.clientSecret())
                .scope("openid", "profile", "email")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .build();
        log.info("People sign in with OIDC at {}", oidc.issuerUri());
        return new InMemoryClientRegistrationRepository(registration);
    }
}
