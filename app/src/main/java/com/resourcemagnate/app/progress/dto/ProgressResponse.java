package com.resourcemagnate.app.progress.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;
import java.math.BigDecimal;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProgressResponse {
    private UUID userId;
    @JsonProperty("isGuest")
    private boolean isGuest;
    private String displayName;
    private BigDecimal credits;
    private Double clickPower;
    private Long diamonds;
    private String equippedToolCode;
    private Instant lastSeenAt;

    @JsonProperty("isGuest")
    public boolean isGuest() {
        return isGuest;
    }
}
