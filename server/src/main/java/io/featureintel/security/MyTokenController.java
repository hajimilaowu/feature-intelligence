package io.featureintel.security;

import io.featureintel.shared.ForbiddenException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Signed-in people make their own personal tokens for their AI tools, so nobody waits for an administrator and every
 * request from their tools acts as them.
 */
@RestController
@RequestMapping("/api/v1/me/tokens")
class MyTokenController {

    record CreateRequest(String name) {
    }

    private final ApiTokenService tokens;
    private final CurrentUser currentUser;

    MyTokenController(ApiTokenService tokens, CurrentUser currentUser) {
        this.tokens = tokens;
        this.currentUser = currentUser;
    }

    @GetMapping
    List<ApiTokenService.TokenInfo> list() {
        return tokens.ofOwner(email());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiTokenService.CreatedToken create(@RequestBody(required = false) CreateRequest request) {
        String email = email();
        String name = request == null || request.name() == null || request.name().isBlank()
                ? "AI 工具（" + email + "）" : request.name();
        return tokens.create(name, email);
    }

    @DeleteMapping("/{id}")
    ApiTokenService.TokenInfo revoke(@PathVariable long id) {
        return tokens.revokeOwn(id, email());
    }

    private String email() {
        if (!currentUser.loginRequired()) {
            throw new ForbiddenException("个人令牌需要先开启登录（OIDC）；没有登录时请向管理员要令牌");
        }
        return currentUser.get().map(CurrentUser.SignedIn::email).filter(e -> e != null && !e.isBlank())
                .orElseThrow(() -> new ForbiddenException("登录信息里没有邮箱，不能生成个人令牌"));
    }
}
