package io.featureintel.security;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Locale;

/** Matches when people sign in with OIDC (see {@link SecurityProperties#loginRequired()}). */
class OidcLoginCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String login = context.getEnvironment().getProperty("fi.security.login", "auto").trim().toUpperCase(Locale.ROOT);
        String issuer = context.getEnvironment().getProperty("fi.security.oidc.issuer-uri");
        SecurityProperties.Login mode = login.isEmpty() ? SecurityProperties.Login.AUTO : SecurityProperties.Login.valueOf(login);
        return SecurityProperties.effectiveLogin(mode, issuer) == SecurityProperties.Login.OIDC;
    }
}
