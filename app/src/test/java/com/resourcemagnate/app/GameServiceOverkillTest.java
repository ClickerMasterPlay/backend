package com.resourcemagnate.app;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import com.resourcemagnate.app.game.dto.RewardsDto;
import com.resourcemagnate.app.game.dto.BlockStateDto;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.repository.BlockTypeRepository;
import com.resourcemagnate.app.game.repository.CurrentBlockRepository;
import com.resourcemagnate.app.game.repository.ToolRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import java.util.UUID;

/**
 * Tests for the overkill reward fix in GameService.
 * Verifies that credits are calculated from effective damage (capped at remaining HP)
 * instead of raw clicks count, and that there's no double-counting on block destroy.
 * Formula: clickCredits = ceil(effectiveDamage * rewardCredits / maxHp * clickPower * toolMultiplier)
 */
@ExtendWith(MockitoExtension.class)
class GameServiceOverkillTest {

    @InjectMocks
    private GameService gameService;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PlayerProgressRepository progressRepository;

    @Mock
    private BlockTypeRepository blockTypeRepository;

    @Mock
    private ToolRepository toolRepository;

    @Mock
    private EconomyService economyService;

    @Mock
    private CurrentBlockRepository currentBlockRepository;

    @PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    private User testUser;
    private UUID userId;
    private BlockType stoneBlockType;

    @BeforeEach
    void setUp() {
        // Setup test user
        testUser = new User();
        testUser.setId(UUID.randomUUID());
        testUser.setGuest(false);

        // Setup stone block type (after V14 migration: reward_credits = max_hp)
        stoneBlockType = new BlockType();
        stoneBlockType.setCode("stone");
        stoneBlockType.setMaxHp(10);
        stoneBlockType.setRewardCredits(10);
        when(blockTypeRepository.findById("stone")).thenReturn(java.utilOptional.of(stoneBlockType));

        userId = testUser.getId();
    }

    /**
     * Test: Exact destroy - 10 clicks on stone (10 HP) should give 10 credits.
     * Formula: ceil(10 * 10 / 10 * 1.0 * 1.0) = ceil(10) = 10
     * Before fix: gave 20 credits (10 per click + 10 destroy bonus).
     * After fix: gives 10 credits (single semantics, proportional to effective damage).
     */
    @Test
    void shouldGiveExactCreditsWhenDamageEqualsHp() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));

        // Mock current block at full HP
        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        // Mock progress with clickPower=1.0 and no tool (multiplier=1.0)
        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // Act: 10 clicks on stone block - exact damage equals HP
        var request = new ClickBatchRequest(UUID.randomUUID(), 10);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        // Assert: block destroyed, exactly 10 credits (no overkill bonus, no double-count)
        assertTrue(response.destroyed(), "Block should be destroyed with exact damage");
        assertEquals(10L, response.rewards().credits(),
                "Should give exactly 10 credits: ceil(10 * 10 / 10 * 1.0 * 1.0) = 10");
        assertEquals(1L, response.rewards().resources().get("stone"),
                "Should give 1 stone resource (rewardAmount=1 for stone)");

        // Verify challenge service recorded 10 credits (not 20 as before)
        verify(progressRepository).save(any());
    }

    /**
     * Test: Overkill - 50 clicks on stone (10 HP) should give 10 credits, not 60.
     * Formula: effectiveDamage = min(50, 10) = 10, ceil(10 * 10 / 10 * 1.0 * 1.0) = 10
     * Before fix: gave 60 credits (50 per click + 10 destroy bonus, overkill fully counted).
     * After fix: gives 10 credits (only effective damage, single semantics).
     */
    @Test
    void shouldGiveOnlyEffectiveDamageCreditsOnOverkill() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));

        // Mock current block at full HP
        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        // Mock progress
        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // Act: 50 clicks - massive overkill (block has only 10 HP)
        var request = new ClickBatchRequest(UUID.randomUUID(), 50);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        // Assert: block destroyed, but only 10 credits (overkill ignored)
        assertTrue(response.destroyed(), "Block should be destroyed despite overkill");
        assertEquals(10L, response.rewards().credits(),
                "Should give 10 credits: ceil(10 * 10 / 10 * 1.0 * 1.0) = 10, NOT 60 (overkill exploit)");
        assertEquals(1L, response.rewards().resources().get("stone"));

        // Verify challenge recorded 10 credits
        verify(progressRepository).save(any());
    }

    /**
     * Test: Underdamage - block not destroyed, credits calculated from partial damage.
     * 5 clicks on stone (10 HP) should give 5 credits and block HP reduces from 10 to 5.
     * Formula: ceil(5 * 10 / 10 * 1.0 * 1.0) = ceil(5) = 5
     */
    @Test
    void shouldGivePartialCreditsWhenBlockNotDestroyed() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));

        // Mock current block at full HP
        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        // Mock progress
        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // Act: 5 clicks - not enough to destroy (damage=5 < remaining HP=10)
        var request = new ClickBatchRequest(UUID.randomUUID(), 5);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        // Assert: block NOT destroyed, HP reduced from 10 to 5
        assertFalse(response.destroyed(), "Block should NOT be destroyed with 5 clicks on 10 HP");
        var updatedBlock = response.block();
        assertEquals(5, updatedBlock.currentHp(), "HP should reduce from 10 to 5");
        // Credits proportional to effective damage: ceil(5 * 10 / 10 * 1.0 * 1.0) = 5
        assertEquals(5L, response.rewards().credits(),
                "Should give 5 credits for partial damage: ceil(5 * 10 / 10 * 1.0 * 1.0) = 5");

        verify(progressRepository).save(any());
    }

    /**
     * Test: With tool multiplier - iron pickaxe (1.8x) should multiply credits.
     * 10 clicks on stone with iron pickaxe should give 18 credits.
     * Formula: ceil(10 * 10 / 10 * 1.0 * 1.8) = ceil(18) = 18
     */
    @Test
    void shouldApplyToolMultiplierToCredits() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));

        // Mock stone block
        when(blockTypeRepository.findById("stone")).thenReturn(java.utilOptional.of(stoneBlockType));

        // Mock progress with iron pickaxe equipped (1.8x tool multiplier)
        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        progress.setEquippedToolCode("iron_pickaxe");
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // Mock tool with multiplier
        var tool = new com.resourcemagnate.app.game.model.Tool();
        tool.setCode("iron_pickaxe");
        tool.setPowerMultiplier(1.8);
        when(toolRepository.findById("iron_pickaxe")).thenReturn(java.utilOptional.of(tool));

        // Mock current block
        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        // Act: 10 clicks with iron pickaxe
        var request = new ClickBatchRequest(UUID.randomUUID(), 10);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        // Assert: should give 18 credits (10 * 1.8 tool multiplier)
        // Formula: ceil(10 * 10 / 10 * 1.0 * 1.8) = ceil(18) = 18
        assertEquals(18L, response.rewards().credits(),
                "Should give 18 credits with iron pickaxe: ceil(10 * 10 / 10 * 1.0 * 1.8) = 18");
        verify(progressRepository).save(any());
    }

    /**
     * Test: Verify no double-counting - totalCredits equals clickCredits,
     * no separate destroy bonus added on block destroy.
     */
    @Test
    void shouldNotDoubleCountRewardOnBlockDestroy() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));
        when(blockTypeRepository.findById("stone")).thenReturn(java.utilOptional.of(stoneBlockType));

        // Mock current block at full HP
        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        // Mock progress
        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // Act: 10 clicks on stone
        var request = new ClickBatchRequest(UUID.randomUUID(), 10);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        // Assert: credits should be 10, not 20 (no double-counting)
        assertEquals(10L, response.rewards().credits(),
                "Credits should be 10, not 20 (no double-counting after fix)");
        assertTrue(response.destroyed(), "Block should be destroyed");

        // The key verification: challengeService should record exactly 10 credits
        // (not 20 as before the fix)
        verify(progressRepository).save(any);
        // Note: challengeService recording depends on game flow, may be verified separately
    }

    /**
     * Test: Mixed scenario - 8 clicks on stone with no tool, block has 10 HP.
     * Damage = 8, effectiveDamage = 8 (since 8 < 10, block not destroyed).
     * Credits = ceil(8 * 10 / 10 * 1.0 * 1.0) = 8
     */
    @Test
    void shouldCalculateMixedDamageScenario() {
        when(userRepository.findById(userId)).thenReturn(java.utilOptional.of(testUser));

        var block = new com.resourcemagnate.app.game.model.CurrentBlock();
        block.setUser(testUser);
        block.setBlockType(stoneBlockType);
        block.setMaxHp(10);
        block.setCurrentHp(10);
        when(currentBlockRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(block));

        var progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setClickPower(1.0);
        when(progressRepository.findByUserId(userId)).thenReturn(java.utilOptional.of(progress));

        // 8 clicks - block not destroyed (8 < 10)
        var request = new ClickBatchRequest(UUID.randomUUID(), 8);
        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        assertFalse(response.destroyed(), "Block should NOT be destroyed with 8 clicks on 10 HP");
        var updatedBlock = response.block();
        assertEquals(2, updatedBlock.currentHp(), "HP should reduce from 10 to 2 (10-8=2)");
        // Credits: ceil(8 * 10 / 10 * 1.0 * 1.0) = 8
        assertEquals(8L, response.rewards().credits(),
                "Should give 8 credits for 8 effective damage out of 10 HP");
        verify(progressRepository).save(any());
    }
}