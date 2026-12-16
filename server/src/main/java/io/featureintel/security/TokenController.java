package io.featureintel.security;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** Token administration. Needs {@code X-Admin-Token} equal to {@code fi.security.admin-token}; disabled when unset. */
@RestController
@RequestMapping("/api/v1/admin/tokens")
class TokenController {

    /** @param ownerEmail set for a personal token: requests made with it act as this person */
    record CreateTokenRequest(String name, String ownerEmail) {
    }

    private final SecurityProperties properties;
    private final ApiTokenService tokens;

    TokenController(SecurityProperties properties, ApiTokenService tokens) {
        this.properties = properties;
        this.tokens = tokens;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiTokenService.CreatedToken create(@RequestHeader(value = "X-Admin-Token", required = false) String admin,
                                        @RequestBody CreateTokenRequest request) {
        check(admin);
        return tokens.create(request.name(), request.ownerEmail());
    }

    @GetMapping
    List<ApiTokenService.TokenInfo> list(@RequestHeader(value = "X-Admin-Token", required = false) String admin) {
        check(admin);
        return tokens.list();
    }

    @DeleteMapping("/{id}")
    ApiTokenService.TokenInfo revoke(@RequestHeader(value = "X-Admin-Token", required = false) String admin,
                                     @PathVariable long id) {
        check(admin);
        return tokens.revoke(id);
    }

    private void check(String admin) {
        if (properties.adminToken() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Token administration is disabled: set FI_ADMIN_TOKEN");
        }
        if (!ApiTokenService.constantTimeEquals(properties.adminToken(), admin)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Missing or wrong X-Admin-Token");
        }
    }
}
