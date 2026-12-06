package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.challenge.ChallengeService;
import com.resourcemagnate.app.city.CityCatalogService;
import com.resourcemagnate.app.city.CityClickBonusService;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.game.ClickRateLimiter;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import com.resourcemagnate.app.game.model.BlockRarity;
import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.model.CurrentBlock;
import com.resourcemagnate.app.game.repository.BlockTypeRepository;
import com.resourcemagnate.app.game.repository.CurrentBlockRepository;
import com.resourcemagnate.app.game.repository.ProcessedClickBatchRepository;
import com.resourcemagnate.app.game.repository.ToolRepository;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameServiceOverkillTest {
    @Spy CityClickBonusService cityClickBonusService =
            new CityClickBonusService(mock(CityBuildingRepository.class), new CityCatalogService());
    @Mock UserRepository users;
    @Mock PlayerProgressRepository progressRepository;
    @Mock BlockTypeRepository blockTypes;
    @Mock CurrentBlockRepository blocks;
    @Mock ToolRepository tools;
    @Mock ProcessedClickBatchRepository batches;
    @Mock ClickRateLimiter limiter;
    @Mock ObjectMapper mapper;
    @Mock EconomyService economy;
    @Mock ChallengeService challenges;
    @InjectMocks GameService service;

    UUID userId;
    User user;
    PlayerProgress progress;
    CurrentBlock block;
    BlockType stone;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        user = new User();
        user.setId(userId);
        progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setCredits(100L);
        progress.setClickPower(1.0);
        progress.setDiamonds(0L);
        lenient().when(economy.toBalance(any())).thenAnswer(invocation -> {
            PlayerProgress p = invocation.getArgument(0);
            return new com.resourcemagnate.app.economy.dto.BalanceResponse(p.getCredits(), p.getDiamonds());
        });
        stone = new BlockType();
        stone.setCode("stone");
        stone.setRarity(BlockRarity.COMMON);
        stone.setMaxHp(10);
        stone.setRewardCredits(10L);
        stone.setRewardDiamonds(0L);
        block = new CurrentBlock();
        block.setUser(user);
        block.setBlockType(stone);
        block.setMaxHp(10);
        block.setCurrentHp(10);
    }

    private ClickBatchResponse click(int clicks) {
        var request = new ClickBatchRequest(UUID.randomUUID(), clicks);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(progressRepository.findByUserIdForUpdate(userId)).thenReturn(Optional.of(progress));
        when(batches.findByUserIdAndClientBatchId(userId, request.clientBatchId()))
                .thenReturn(Optional.empty());
        when(limiter.allow(userId)).thenReturn(true);
        when(blocks.findByUserIdForUpdate(userId)).thenReturn(Optional.of(block));
        when(mapper.valueToTree(any(ClickBatchResponse.class)))
                .thenReturn(new ObjectMapper().createObjectNode());
        doAnswer(invocation -> {
            java.math.BigDecimal amount = invocation.getArgument(1);
            progress.setCredits(progress.getCredits().add(amount));
            return null;
        }).when(economy).creditCredits(eq(progress), any(java.math.BigDecimal.class));
        if (Math.ceil(clicks * progress.getClickPower()) >= block.getCurrentHp()) {
            when(blockTypes.findById(anyString())).thenAnswer(invocation -> {
                if ("stone".equals(invocation.getArgument(0))) return Optional.of(stone);
                BlockType iron = new BlockType();
                iron.setCode("iron");
                iron.setRarity(BlockRarity.UNCOMMON);
                iron.setMaxHp(25);
                iron.setRewardCredits(25L);
                iron.setRewardDiamonds(0L);
                return Optional.of(iron);
            });
        }
        return service.processClickBatch(userId, request);
    }

    @Test
    void exactDestroyPaysBlockRewardOnlyOnce() {
        var response = click(10);
        assertTrue(response.destroyed());
        assertEquals(10L, response.rewards().credits());
        assertEquals(110L, response.balance().credits());
        verify(challenges).recordClickBatch(userId, 10, 1L, java.math.BigDecimal.TEN);
        verify(economy).recordCurrencyOperation(eq(userId), eq(LedgerOperationType.CLICK_REWARD),
                eq(java.math.BigDecimal.TEN), isNull(), eq("stone"), isNull(), eq(java.math.BigDecimal.valueOf(110)), eq(0L));
    }

    @Test
    void excessDamageIsSpentOnSubsequentBlocksWithoutBonusMultiplier() {
        var response = click(50);
        assertTrue(response.destroyed());
        assertEquals(50L, response.rewards().credits());
        assertEquals(150L, response.balance().credits());
        assertEquals("iron", response.block().type());
        assertEquals(25, response.block().currentHp());
        verify(challenges).recordClickBatch(userId, 50, 5L, java.math.BigDecimal.valueOf(50));
    }

    @Test
    void damagedBlockPaysOnlyForRemainingHpAndTransfersTheRest() {
        block.setCurrentHp(2);
        var response = click(50);
        assertTrue(response.destroyed());
        assertEquals(50L, response.rewards().credits());
        assertEquals(150L, response.balance().credits());
        assertEquals("iron", response.block().type());
        assertEquals(17, response.block().currentHp());
        verify(economy).recordCurrencyOperation(eq(userId), eq(LedgerOperationType.CLICK_REWARD),
                eq(java.math.BigDecimal.valueOf(2)), isNull(), eq("stone"), isNull(), eq(java.math.BigDecimal.valueOf(102)), eq(0L));
    }

    @Test
    void partialDamagePaysProportionally() {
        var response = click(5);
        assertFalse(response.destroyed());
        assertEquals(5, response.block().currentHp());
        assertEquals(5L, response.rewards().credits());
        assertEquals(105L, response.balance().credits());
        verify(challenges).recordClickBatch(userId, 5, 0L, java.math.BigDecimal.valueOf(5));
        verify(blocks, never()).delete(any());
    }

    @Test
    void upgradedPowerIsAppliedOnlyOnceToTheWholeDamageBudget() {
        progress.setClickPower(3.0);
        var response = click(5);
        assertTrue(response.destroyed());
        assertEquals(15L, response.rewards().credits());
        assertEquals(115L, response.balance().credits());
        assertEquals(5, response.block().currentHp());
    }
}
