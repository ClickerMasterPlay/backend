package com.resourcemagnate.app.city.repository;

import com.resourcemagnate.app.city.model.CityBuildRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CityBuildRequestRepository extends JpaRepository<CityBuildRequest, UUID> {
    Optional<CityBuildRequest> findByIdempotencyKey(UUID idempotencyKey);

    /** Reserve and complete in a single caller-owned transaction; never commit PROCESSING. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO city_build_requests
                (id, user_id, idempotency_key, building_code, credits_cost, diamonds_cost)
            VALUES (:id, :userId, :key, :code, :credits, :diamonds)
            ON CONFLICT (idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int reserve(@Param("id") UUID id, @Param("userId") UUID userId,
                @Param("key") UUID idempotencyKey, @Param("code") String buildingCode,
                @Param("credits") long creditsCost, @Param("diamonds") long diamondsCost);
}
