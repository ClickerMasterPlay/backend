package com.resourcemagnate.app.game;

import com.resourcemagnate.app.auth.CurrentUser;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/game")
@RequiredArgsConstructor
public class GameController {

    private final GameService gameService;

    @GetMapping("/current-block")
    public ResponseEntity<com.resourcemagnate.app.game.dto.BlockStateDto> currentBlock(
            @CurrentUser UUID userId
    ) {
        return ResponseEntity.ok(gameService.getCurrentBlock(userId));
    }

    @PostMapping("/click-batch")
    public ResponseEntity<ClickBatchResponse> processClickBatch(
            @CurrentUser UUID userId,
            @Valid @RequestBody ClickBatchRequest request
    ) {
        return ResponseEntity.ok(
                gameService.processClickBatch(userId, request)
        );
    }
}
