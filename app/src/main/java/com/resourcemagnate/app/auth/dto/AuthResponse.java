package com.resourcemagnate.app.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;
import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthResponse {
    private UUID userId;
    @JsonProperty("isGuest")
    private boolean isGuest;
    private String displayName;
    private BigDecimal credits;
    private Long diamonds;
    private Double clickPower;
    @Builder.Default
    private Long offlineDiamonds = 0L;
    @Builder.Default
    private Long offlineCredits = 0L;

    @lombok.ToString.Exclude
    private String accessToken;
    @lombok.ToString.Exclude
    private String refreshToken;
    private String tokenType;
    /** Access token lifetime in seconds. */
    private Long expiresIn;

    @JsonProperty("isGuest")
    public boolean isGuest() {
        return isGuest;
    }
}
