package com.resourcemagnate.app.leaderboard;

import com.resourcemagnate.app.auth.CurrentUser;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.leaderboard.dto.LeaderboardResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/leaderboard")
@RequiredArgsConstructor
public class LeaderboardController {

    private final LeaderboardService leaderboardService;

    @GetMapping
    public ResponseEntity<LeaderboardResponse> getLeaderboard(
            @CurrentUser UUID userId,
            @RequestParam(value = "top", defaultValue = "100") int topLimit
    ) {
        if (userId == null) {
            throw new BusinessException("VALIDATION_ERROR", "Authentication is required");
        }
        
        LeaderboardResponse response = leaderboardService.getLeaderboard(userId, topLimit);
        return ResponseEntity.ok(response);
    }

    @PostMapping("/refresh")
    public ResponseEntity<Void> refreshLeaderboard(
            @CurrentUser UUID userId
    ) {
        if (userId == null) {
            throw new BusinessException("VALIDATION_ERROR", "Authentication is required");
        }
        
        leaderboardService.updatePlayerScore(userId);
        return ResponseEntity.ok().build();
    }
}