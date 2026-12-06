package com.resourcemagnate.app.city;

import com.resourcemagnate.app.auth.CurrentUser;
import com.resourcemagnate.app.city.dto.CityResponse;
import com.resourcemagnate.app.city.dto.CityBuildResponse;
import com.resourcemagnate.app.city.dto.CityCollectionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/city")
@RequiredArgsConstructor
public class CityController {
    private final CityService cityService;
    private final CityCommandService commandService;

    @GetMapping
    public ResponseEntity<CityResponse> getCity(@CurrentUser UUID userId) {
        return ResponseEntity.ok(cityService.getCity(userId));
    }

    @PostMapping("/buildings/{buildingCode}/build")
    public ResponseEntity<CityBuildResponse> build(
            @CurrentUser UUID userId,
            @PathVariable String buildingCode,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID key
    ) {
        return ResponseEntity.ok(commandService.build(userId, buildingCode, key));
    }

    @PostMapping("/collect")
    public ResponseEntity<CityCollectionResponse> collect(@CurrentUser UUID userId) {
        return ResponseEntity.ok(commandService.collect(userId));
    }
}
