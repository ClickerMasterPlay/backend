package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.config.AuthProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * Temporary bridge for clients that still send {@code X-User-Id} instead of a
 * Bearer token. Active only while {@code app.auth.legacy-x-user-id} is true and
 * only when no {@code Authorization} header is present, so a real JWT always
 * wins. Remove this filter once all clients are migrated.
 */
@RequiredArgsConstructor
@Slf4j
public class LegacyUserIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-User-Id";

    private final AuthProperties properties;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (properties.legacyXUserId()
                && request.getHeader("Authorization") == null
                && isUnauthenticated(SecurityContextHolder.getContext().getAuthentication())) {

            String raw = request.getHeader(HEADER);
            if (raw != null && !raw.isBlank()) {
                try {
                    UUID userId = UUID.fromString(raw.trim());
                    var authentication = new UsernamePasswordAuthenticationToken(
                            userId, null, List.of());
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                } catch (IllegalArgumentException ex) {
                    log.debug("Ignoring malformed {} header", HEADER);
                }
            }
        }
        filterChain.doFilter(request, response);
    }

    /**
     * The anonymous filter runs earlier in the chain and installs an
     * AnonymousAuthenticationToken; treat that the same as "no authentication"
     * so the legacy header can still identify the caller.
     */
    private boolean isUnauthenticated(Authentication authentication) {
        return authentication == null
                || authentication instanceof AnonymousAuthenticationToken;
    }
}
