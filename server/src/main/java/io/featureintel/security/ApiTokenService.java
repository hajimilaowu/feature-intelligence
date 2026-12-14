package io.featureintel.security;

import io.featureintel.shared.BadRequestException;
import io.featureintel.shared.NotFoundException;
import io.featureintel.shared.Sql;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** API tokens for machine callers. The raw token is shown once at creation; only its SHA-256 hash is stored. */
@Service
public class ApiTokenService {

    public record TokenInfo(long id, String name, Instant createdAt, Instant lastUsedAt, Instant revokedAt) {
    }

    public record CreatedToken(TokenInfo info, String token) {
    }

    private static final String PREFIX = "fi_";
    private final SecureRandom random = new SecureRandom();
    private final JdbcClient jdbc;

    ApiTokenService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public CreatedToken create(String name) {
        if (name == null || name.isBlank() || name.length() > 200) {
            throw new BadRequestException("name is required (up to 200 characters)");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long id = jdbc.sql("insert into api_token(name, token_hash) values (?, ?) returning id")
                .params(name.strip(), hash(token)).query(Long.class).single();
        return new CreatedToken(get(id), token);
    }

    public List<TokenInfo> list() {
        return jdbc.sql("select * from api_token order by id").query(this::row).list();
    }

    public TokenInfo revoke(long id) {
        if (jdbc.sql("update api_token set revoked_at = coalesce(revoked_at, now()) where id = ?").param(id).update() == 0) {
            throw new NotFoundException("Token " + id + " not found");
        }
        return get(id);
    }

    /** True when the token exists and is not revoked; records when it was last used. */
    public boolean verify(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 200) {
            return false;
        }
        return jdbc.sql("""
                        update api_token set last_used_at = now()
                        where token_hash = ? and revoked_at is null""")
                .param(hash(token)).update() == 1;
    }

    private TokenInfo get(long id) {
        return jdbc.sql("select * from api_token where id = ?").param(id).query(this::row).single();
    }

    private TokenInfo row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new TokenInfo(rs.getLong("id"), rs.getString("name"), Sql.instant(rs, "created_at"),
                Sql.instant(rs, "last_used_at"), Sql.instant(rs, "revoked_at"));
    }

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
