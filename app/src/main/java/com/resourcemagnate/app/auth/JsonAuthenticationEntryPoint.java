package com.resourcemagnate.app.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import com.resourcemagnate.app.common.exception.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * Returns JSON {@link ApiError} bodies for 401 responses produced by the
 * security filter chain (missing / invalid / expired Bearer token).
 */
@Component
@RequiredArgsConstructor
public class JsonAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;

    @Override
    public void commence(HttpServletRequest request,
                         HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader("WWW-Authenticate", "Bearer");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        ApiError body = ApiError.of(
                CurrentUserArgumentResolver.UNAUTHORIZED,
                authException.getMessage() != null
                        ? authException.getMessage()
                        : "Authentication required");
        objectMapper.writeValue(response.getWriter(), body);
    }
}
