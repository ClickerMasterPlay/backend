package com.resourcemagnate.app.city.model;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "city_build_requests", uniqueConstraints = @UniqueConstraint(
        name = "uq_city_build_requests_idempotency", columnNames = "idempotency_key"))
@Getter
@Setter
@NoArgsConstructor
public class CityBuildRequest {
    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private UUID idempotencyKey;

    @Column(name = "building_code", nullable = false, updatable = false, length = 32)
    private String buildingCode;

    @Column(name = "credits_cost", nullable = false, updatable = false)
    private Long creditsCost;

    @Column(name = "diamonds_cost", nullable = false, updatable = false)
    private Long diamondsCost;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CityBuildRequestStatus status = CityBuildRequestStatus.PROCESSING;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_json", columnDefinition = "jsonb")
    private JsonNode responseJson;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
