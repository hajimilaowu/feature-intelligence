package io.featureintel.security;

import io.featureintel.shared.ForbiddenException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Locale;
import java.util.Optional;

/**
 * Who an AI-tool request speaks for. A personal API token answers that by itself; otherwise the client's git email
 * is taken at its word, unless {@code fi.security.personal-tokens=required}.
 */
@Component
public class TokenIdentity {

    static final String OWNER_ATTRIBUTE = "fi.token.owner";

    private final SecurityProperties properties;

    TokenIdentity(SecurityProperties properties) {
        this.properties = properties;
    }

    /** The owner of the personal token on the current request, if any. */
    public Optional<String> owner() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return Optional.empty();
        }
        HttpServletRequest request = attrs.getRequest();
        return Optional.ofNullable((String) request.getAttribute(OWNER_ATTRIBUTE));
    }

    /**
     * The email to act as.
     *
     * @param claimed what the client sent (its git email)
     * @param acting  true when the request changes or reads something on the person's behalf (their notifications,
     *                progress, requirement changes); false for recording an AI session
     */
    public String effectiveEmail(String claimed, boolean acting) {
        Optional<String> owner = owner();
        if (owner.isPresent()) {
            return owner.get();
        }
        if (properties.ingestAuth() == SecurityProperties.IngestAuth.REQUIRED
                && properties.personalTokens() == SecurityProperties.PersonalTokens.REQUIRED) {
            if (acting) {
                throw new ForbiddenException("这个操作需要个人令牌：在网页「我的 Feature」里生成一个，然后用 FI_TOKEN=<令牌> 重新运行 install");
            }
            return null;
        }
        return claimed == null || claimed.isBlank() ? null : claimed.trim().toLowerCase(Locale.ROOT);
    }
}
