package com.resourcemagnate.app.auth.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** Body for {@code /auth/refresh} and {@code /auth/logout}. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RefreshTokenRequest {
    @NotBlank
    @jakarta.validation.constraints.Size(max = 256)
    @lombok.ToString.Exclude
    private String refreshToken;
}
