package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.progress.dto.ProgressResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void guestFlag_shouldBeSerializedAsIsGuestForFrontendContract() throws Exception {
        String authJson = objectMapper.writeValueAsString(AuthResponse.builder()
                .userId(UUID.randomUUID())
                .isGuest(true)
                .offlineDiamonds(0L)
                .build());
        String progressJson = objectMapper.writeValueAsString(ProgressResponse.builder()
                .userId(UUID.randomUUID())
                .isGuest(true)
                .diamonds(0L)
                .build());

        assertTrue(authJson.contains("\"isGuest\":true"));
        assertTrue(progressJson.contains("\"isGuest\":true"));
        assertFalse(authJson.contains("\"guest\":"));
        assertFalse(progressJson.contains("\"guest\":"));
    }

    @Test
    void balancesAndRewardsContainExactlyTwoNumericCurrencies() throws Exception {
        for (Object value : new Object[]{
                new com.resourcemagnate.app.economy.dto.BalanceResponse(1500, 12),
                new com.resourcemagnate.app.game.dto.BalanceDto(1500, 12),
                new com.resourcemagnate.app.game.dto.RewardsDto(1500, 12)}) {
            var json = objectMapper.valueToTree(value);
            assertEquals(2, json.size());
            assertEquals(1500L, json.get("credits").asLong());
            assertEquals(12L, json.get("diamonds").asLong());
            assertTrue(json.get("credits").isNumber());
            assertTrue(json.get("diamonds").isIntegralNumber());
            assertFalse(json.has("resources"));
        }
        var auth = objectMapper.valueToTree(AuthResponse.builder()
                .credits(java.math.BigDecimal.valueOf(1500)).diamonds(12L).offlineCredits(10L).offlineDiamonds(0L).build());
        assertEquals(12L, auth.get("diamonds").asLong());
        assertFalse(auth.has("offlineRewards"));
        var progress = objectMapper.valueToTree(ProgressResponse.builder()
                .credits(java.math.BigDecimal.valueOf(1500)).diamonds(12L).build());
        assertEquals(12L, progress.get("diamonds").asLong());
        assertFalse(progress.has("resources"));
    }
}
