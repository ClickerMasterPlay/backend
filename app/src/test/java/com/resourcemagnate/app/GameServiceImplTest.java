package com.resourcemagnate.app;


import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.challenge.ChallengeService;
import com.resourcemagnate.app.city.CityCatalogService;
import com.resourcemagnate.app.city.CityClickBonusService;
import com.resourcemagnate.app.city.repository.CityBuildingRepository;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.game.ClickRateLimiter;
import com.resourcemagnate.app.game.BlockProgression;
import com.resourcemagnate.app.game.GameService;
import com.resourcemagnate.app.game.dto.ClickBatchRequest;
import com.resourcemagnate.app.game.dto.ClickBatchResponse;
import com.resourcemagnate.app.game.model.BlockRarity;
import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.model.CurrentBlock;
import com.resourcemagnate.app.game.model.ProcessedClickBatch;
import com.resourcemagnate.app.game.model.Tool;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GameServiceImplTest {
    @Spy
    private CityClickBonusService cityClickBonusService =
            new CityClickBonusService(mock(CityBuildingRepository.class), new CityCatalogService());

    @Test
    void blockProgression_shouldUnlockAllConfiguredRarities() {
        assertEquals("stone", BlockProgression.typeCode(0));
        assertEquals("iron", BlockProgression.typeCode(5));
        assertEquals("gold", BlockProgression.typeCode(15));
        assertEquals("diamond", BlockProgression.typeCode(30));
        assertEquals("netherite", BlockProgression.typeCode(50));
    }

    @Mock
    private UserRepository userRepository;

    @Mock
    private PlayerProgressRepository progressRepository;

    @Mock
    private BlockTypeRepository blockTypeRepository;

    @Mock
    private CurrentBlockRepository currentBlockRepository;

    @Mock
    private ToolRepository toolRepository;

    @Mock
    private ProcessedClickBatchRepository batchRepository;

    @Mock
    private ClickRateLimiter clickRateLimiter;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private EconomyService economyService;

    @Mock
    private ChallengeService challengeService;

    @InjectMocks
    private GameService gameService;

    private UUID userId;
    private UUID batchId;
    private User user;
    private PlayerProgress progress;
    private BlockType blockType;
    private CurrentBlock currentBlock;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        batchId = UUID.randomUUID();

        user = new User();
        user.setId(userId);

        progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setCredits(100L);
        progress.setClickPower(1.0);
        progress.setEquippedToolCode(null);
        progress.setDiamonds(0L);

        blockType = new BlockType();
        blockType.setCode("stone");
        blockType.setRarity(BlockRarity.COMMON);
        blockType.setMaxHp(10);
        blockType.setRewardCredits(10L); // base = 1.0
        blockType.setRewardDiamonds(0L);
        lenient().when(economyService.toBalance(any())).thenAnswer(invocation -> {
            PlayerProgress p = invocation.getArgument(0);
            return new com.resourcemagnate.app.economy.dto.BalanceResponse(p.getCredits(), p.getDiamonds());
        });

        currentBlock = new CurrentBlock();
        currentBlock.setUserId(userId);
        currentBlock.setUser(user);
        currentBlock.setBlockType(blockType);
        currentBlock.setCurrentHp(10);
        currentBlock.setMaxHp(10);
    }

    @Test
    void processClickBatch_shouldDamageBlockAndSaveResponse() {
        ClickBatchRequest request = new ClickBatchRequest(batchId, 5);

        when(userRepository.findById(userId))
                .thenReturn(Optional.of(user));

        when(progressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(progress));

        when(batchRepository.findByUserIdAndClientBatchId(userId, batchId))
                .thenReturn(Optional.empty());

        when(clickRateLimiter.allow(userId)).thenReturn(true);

        when(currentBlockRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(currentBlock));

        // 5 кликов * 1.0 силы = 5 урона.
        when(objectMapper.valueToTree(any(ClickBatchResponse.class)))
                .thenReturn(new ObjectMapper().createObjectNode());

        // Mock economyService to add credits
        doAnswer(invocation -> {
            PlayerProgress target = invocation.getArgument(0);
            java.math.BigDecimal amount = invocation.getArgument(1);
            target.setCredits(target.getCredits().add(amount));
            return null;
        }).when(economyService).creditCredits(any(PlayerProgress.class), any(java.math.BigDecimal.class));

        ClickBatchResponse response =
                gameService.processClickBatch(userId, request);

        assertFalse(response.destroyed());
        assertEquals(5, response.block().currentHp());
        // Credits earned: base=1.0, clickPower=1.0, tool=1.0 -> 1.0 per click
        // 5 clicks * 1.0 = 5
        assertEquals(105L, response.balance().credits());

        verify(currentBlockRepository).save(currentBlock);
        verify(batchRepository).save(any(ProcessedClickBatch.class));
        verify(challengeService).recordClickBatch(userId, 5, 0L, java.math.BigDecimal.valueOf(5));

        verify(progressRepository).save(progress);
        verify(currentBlockRepository, never()).delete(any(CurrentBlock.class));
    }

    @Test
    void processClickBatch_shouldRejectWhenRateLimitExceeded() {
        ClickBatchRequest request = new ClickBatchRequest(batchId, 10);

        when(userRepository.findById(userId))
                .thenReturn(Optional.of(user));

        when(progressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(progress));

        when(batchRepository.findByUserIdAndClientBatchId(userId, batchId))
                .thenReturn(Optional.empty());

        when(clickRateLimiter.allow(userId)).thenReturn(false);

        BusinessException exception = assertThrows(
                BusinessException.class,
                () -> gameService.processClickBatch(userId, request)
        );

        assertEquals("RATE_LIMIT_EXCEEDED", exception.getErrorCode());

        assertEquals(100L, progress.getCredits());

        verify(currentBlockRepository, never())
                .findByUserIdForUpdate(any(UUID.class));

        verify(currentBlockRepository, never())
                .save(any(CurrentBlock.class));

        verify(progressRepository, never())
                .save(any(PlayerProgress.class));

        verify(batchRepository, never())
                .save(any(ProcessedClickBatch.class));
    }

    @Test
    void processClickBatch_shouldRoundTheWholeBudgetOnceBeforeCarryingDamage() {
        progress.setClickPower(1.2);
        currentBlock.setCurrentHp(1);
        var request = new ClickBatchRequest(batchId, 5); // ceil(5*1.2)=6, NOT 5*ceil(1.2)
        stubAcceptedClick(request);
        when(blockTypeRepository.findById("stone")).thenReturn(Optional.of(blockType));
        var response = gameService.processClickBatch(userId, request);
        assertEquals(6L, response.rewards().credits());
        assertEquals(5, response.block().currentHp());
        verify(challengeService).recordClickBatch(userId, 5, 1L, java.math.BigDecimal.valueOf(6));
    }

    @Test
    void processClickBatch_shouldRejectInvalidOrUnrepresentablePowerBeforeWritingRewards() {
        var request = new ClickBatchRequest(batchId, 5);
        stubAcceptedClick(request);
        for (double power : new double[]{0, -1, Double.NaN, Double.POSITIVE_INFINITY,
                (double) Long.MAX_VALUE / 5}) {
            progress.setClickPower(power);
            assertThrows(IllegalStateException.class, () -> gameService.processClickBatch(userId, request));
        }
        verifyNoInteractions(economyService);
        verify(batchRepository, never()).save(any());
        verify(currentBlockRepository, never()).save(any());
        verify(progressRepository, never()).save(any());
    }

    @Test
    void processClickBatch_shouldStillRejectMalformedBatchesBeforeLoadingPlayer() {
        for (Integer clicks : new Integer[]{null, 0, -1, 51}) {
            assertThrows(BusinessException.class, () -> gameService.processClickBatch(
                    userId, new ClickBatchRequest(batchId, clicks)));
        }
        assertThrows(BusinessException.class, () -> gameService.processClickBatch(userId, null));
        assertThrows(BusinessException.class, () -> gameService.processClickBatch(
                userId, new ClickBatchRequest(null, 5)));
        verifyNoInteractions(userRepository, progressRepository, economyService);
    }

    @Test
    void processClickBatch_shouldApplyEquippedToolMultiplier() {
        progress.setEquippedToolCode("iron_pickaxe");
        Tool tool = new Tool();
        tool.setCode("iron_pickaxe");
        tool.setPowerMultiplier(1.8);
        ClickBatchRequest request = new ClickBatchRequest(batchId, 5);

        stubAcceptedClick(request);
        when(toolRepository.findById("iron_pickaxe"))
                .thenReturn(Optional.of(tool));

        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        assertFalse(response.destroyed());
        // Damage: 5 * 1.0 * 1.8 = 9 -> ceil = 9, HP 10 - 9 = 1
        assertEquals(1, response.block().currentHp());
        // Credits: base=1.0, clickPower=1.0, tool=1.8 -> 1.8 per click
        // 5 clicks * 1.8 = 9
        assertEquals(109L, response.balance().credits());
        verify(toolRepository).findById("iron_pickaxe");
    }

    @Test
    void processClickBatch_shouldRewardDestroyedBlockAndWriteLedger() {
        currentBlock.setCurrentHp(10);
        blockType.setRewardCredits(10L); // base = 1.0
        blockType.setRewardDiamonds(2L);
        ClickBatchRequest request = new ClickBatchRequest(batchId, 10);

        stubAcceptedClick(request);
        when(blockTypeRepository.findById("stone"))
                .thenReturn(Optional.of(blockType));
        doAnswer(invocation -> {
            PlayerProgress target = invocation.getArgument(0);
            java.math.BigDecimal amount = invocation.getArgument(1);
            target.setCredits(target.getCredits().add(amount));
            return null;
        }).when(economyService).creditCredits(any(PlayerProgress.class), any(java.math.BigDecimal.class));
        doAnswer(invocation -> {
            PlayerProgress target = invocation.getArgument(0);
            long amount = invocation.getArgument(1);
            target.setDiamonds(target.getDiamonds() + amount);
            return null;
        }).when(economyService).creditDiamonds(
                any(PlayerProgress.class), anyLong()
        );

        ClickBatchResponse response = gameService.processClickBatch(userId, request);

        assertTrue(response.destroyed());
        // clickCredits: effective damage = 10 HP, rewardPerClick = 1.0 per HP
        // 10 credits for the effective damage (no overkill bonus)
        // destroy reward is not added separately (single semantics)
        assertEquals(10L, response.rewards().credits());
        assertEquals(2L, response.rewards().diamonds());
        assertEquals(110L, response.balance().credits());
        assertEquals(2L, response.balance().diamonds());
        verify(progressRepository).save(progress);
        verify(challengeService).recordClickBatch(userId, 10, 1L, java.math.BigDecimal.TEN);
        verify(economyService).recordCurrencyOperation(
                userId,
                LedgerOperationType.CLICK_REWARD,
                java.math.BigDecimal.TEN,
                null,
                "stone",
                null,
                java.math.BigDecimal.valueOf(110), 0L
        );
        // Resource drop must be ledgered too, with amount = credits delta (0).
        verify(economyService).recordDiamondOperation(
                userId,
                LedgerOperationType.CLICK_REWARD,
                2L,
                java.math.BigDecimal.valueOf(110), 2L
        );
    }

    @Test
    void getCurrentBlock_shouldReturnExistingBlock() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(currentBlockRepository.findByUserId(userId))
                .thenReturn(Optional.of(currentBlock));

        var response = gameService.getCurrentBlock(userId);

        assertEquals("stone", response.type());
        assertEquals(10, response.currentHp());
        assertEquals(10, response.maxHp());
        verify(currentBlockRepository, never()).save(any());
    }

@Test
    void getCurrentBlock_shouldCreateDefaultBlockWhenMissing() {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(currentBlockRepository.findByUserId(userId)).thenReturn(Optional.empty());
        when(blockTypeRepository.findById("stone"))
                .thenReturn(Optional.of(blockType));
        when(currentBlockRepository.save(any(CurrentBlock.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        var response = gameService.getCurrentBlock(userId);

        assertEquals("stone", response.type());
        assertEquals(10, response.currentHp());
        assertEquals(10, response.maxHp());
        verify(currentBlockRepository).save(any(CurrentBlock.class));
    }

    private void stubAcceptedClick(ClickBatchRequest request) {
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(progressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(progress));
        when(batchRepository.findByUserIdAndClientBatchId(
                userId, request.clientBatchId()
        )).thenReturn(Optional.empty());
        when(clickRateLimiter.allow(userId)).thenReturn(true);
        when(currentBlockRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(currentBlock));
        lenient().when(objectMapper.valueToTree(any(ClickBatchResponse.class)))
                .thenReturn(new ObjectMapper().createObjectNode());
        // Mock economyService to actually add credits - use lenient to allow override in tests
        lenient().doAnswer(invocation -> {
            PlayerProgress target = invocation.getArgument(0);
            java.math.BigDecimal amount = invocation.getArgument(1);
            target.setCredits(target.getCredits().add(amount));
            return null;
        }).when(economyService).creditCredits(any(PlayerProgress.class), any(java.math.BigDecimal.class));
    }
}
