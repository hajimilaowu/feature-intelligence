package io.featureintel.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Optional;

/** Who is signed in, for modules that act on behalf of a person. */
@Component
public class CurrentUser {

    /** A signed-in person as the identity provider describes them. The email links them to their commits. */
    public record SignedIn(String subject, String name, String email) {
    }

    private final SecurityProperties properties;

    CurrentUser(SecurityProperties properties) {
        this.properties = properties;
    }

    /** True when people sign in; actions then run as the signed-in person instead of a person the client names. */
    public boolean loginRequired() {
        return properties.loginRequired();
    }

    public Optional<SignedIn> get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof OidcUser user)) {
            return Optional.empty();
        }
        Object email = user.getClaims().get(properties.oidc().emailClaim());
        String name = user.getFullName() != null ? user.getFullName()
                : user.getPreferredUsername() != null ? user.getPreferredUsername() : user.getSubject();
        return Optional.of(new SignedIn(user.getSubject(), name,
                email == null ? null : email.toString().trim().toLowerCase(Locale.ROOT)));
    }
}
