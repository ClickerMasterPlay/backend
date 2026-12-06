package com.resourcemagnate.app.city.repository;

import com.resourcemagnate.app.city.model.CityBuilding;
import com.resourcemagnate.app.city.model.CityBuildingId;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface CityBuildingRepository extends JpaRepository<CityBuilding, CityBuildingId> {
    List<CityBuilding> findAllByUserId(UUID userId);
    boolean existsByUserIdAndBuildingCode(UUID userId, String buildingCode);

    // Writes must acquire player_progress FOR UPDATE before this lock.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from CityBuilding b where b.userId = :userId order by b.buildingCode")
    List<CityBuilding> findAllByUserIdForUpdate(@Param("userId") UUID userId);
}
