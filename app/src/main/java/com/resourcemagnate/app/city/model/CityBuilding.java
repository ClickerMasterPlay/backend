package com.resourcemagnate.app.city.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "city_buildings")
@IdClass(CityBuildingId.class)
@Getter
@Setter
@NoArgsConstructor
public class CityBuilding {
    @Id
    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Id
    @Column(name = "building_code", nullable = false, length = 32)
    private String buildingCode;

    @Column(name = "built_at", nullable = false, updatable = false)
    private Instant builtAt;

    @Column(name = "last_collected_at")
    private Instant lastCollectedAt;
}
