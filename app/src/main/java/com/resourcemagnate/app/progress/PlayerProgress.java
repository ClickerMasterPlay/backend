package com.resourcemagnate.app.progress;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;
import java.math.BigDecimal;

@Entity
@Table(name = "player_progress")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlayerProgress {

    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "credits", nullable = false, columnDefinition = "numeric")
    @Builder.Default
    private BigDecimal credits = BigDecimal.ZERO;

    public void setCredits(BigDecimal credits) { this.credits = credits; }
    public void setCredits(long credits) { this.credits = BigDecimal.valueOf(credits); }

    @Column(name = "click_power", nullable = false)
    @Builder.Default
    private Double clickPower = 1.0;

    @Column(name = "equipped_tool_code")
    private String equippedToolCode;

    @Column(name = "diamonds", nullable = false)
    @Builder.Default
    private Long diamonds = 0L;

    @Column(name = "last_seen_at", nullable = false)
    @Builder.Default
    private Instant lastSeenAt = Instant.now();

    @Version
    @Column(name = "version", nullable = false)
    @Builder.Default
    private Long version = 0L;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
