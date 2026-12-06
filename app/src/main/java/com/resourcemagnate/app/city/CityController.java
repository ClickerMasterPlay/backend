package com.resourcemagnate.app.city;

import com.resourcemagnate.app.auth.CurrentUser;
import com.resourcemagnate.app.city.dto.CityResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/city")
@RequiredArgsConstructor
public class CityController {
    private final CityService cityService;

    @GetMapping
    public ResponseEntity<CityResponse> getCity(@CurrentUser UUID userId) {
        return ResponseEntity.ok(cityService.getCity(userId));
    }
}
