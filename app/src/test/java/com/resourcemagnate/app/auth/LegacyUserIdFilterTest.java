package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.config.AuthProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LegacyUserIdFilterTest {
    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void enabledBridgeAcceptsHeaderEvenAfterAnonymousFilter() throws Exception {
        UUID userId = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymous", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        var request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", userId.toString());
        filter(true).doFilter(request, new MockHttpServletResponse(), (req, res) ->
                assertEquals(userId, SecurityContextHolder.getContext().getAuthentication().getPrincipal()));
    }

    @Test
    void disabledBridgeIgnoresUserId() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", UUID.randomUUID().toString());
        filter(false).doFilter(request, new MockHttpServletResponse(), (req, res) ->
                assertNull(SecurityContextHolder.getContext().getAuthentication()));
    }

    @Test
    void bearerHeaderNeverFallsBackToUserId() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", UUID.randomUUID().toString());
        request.addHeader("Authorization", "Bearer invalid");
        filter(true).doFilter(request, new MockHttpServletResponse(), (req, res) ->
                assertNull(SecurityContextHolder.getContext().getAuthentication()));
    }

    @Test
    void malformedUserIdDoesNotAuthenticate() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", "not-a-uuid");
        filter(true).doFilter(request, new MockHttpServletResponse(), (req, res) ->
                assertNull(SecurityContextHolder.getContext().getAuthentication()));
    }

    private LegacyUserIdFilter filter(boolean enabled) {
        return new LegacyUserIdFilter(new AuthProperties(null, null, null, enabled, 10, null));
    }
}
