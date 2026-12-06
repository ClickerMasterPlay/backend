package com.resourcemagnate.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.dailyreward.DailyRewardCatalog;
import com.resourcemagnate.app.dailyreward.DailyRewardService;
import com.resourcemagnate.app.dailyreward.model.DailyRewardClaim;
import com.resourcemagnate.app.dailyreward.model.DailyRewardProgress;
import com.resourcemagnate.app.dailyreward.repository.DailyRewardClaimRepository;
import com.resourcemagnate.app.dailyreward.repository.DailyRewardProgressRepository;
import com.resourcemagnate.app.economy.EconomyService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.model.LedgerOperationType;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static com.resourcemagnate.app.DecimalAssertions.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DailyRewardServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-09T10:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-11-09");

    @Mock private DailyRewardProgressRepository dailyProgressRepository;
    @Mock private DailyRewardClaimRepository claimRepository;
    @Mock private PlayerProgressRepository playerProgressRepository;
    @Mock private UserRepository userRepository;
    private EconomyService economyService;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private DailyRewardService service;
    private UUID userId;
    private UUID idempotencyKey;
    private PlayerProgress player;
    private DailyRewardProgress dailyProgress;

    @BeforeEach
    void setUp() {
        economyService = spy(new EconomyService(userRepository, playerProgressRepository,
                mock(com.resourcemagnate.app.economy.repository.LedgerRepository.class)));
        service = new DailyRewardService(
                new DailyRewardCatalog(),
                dailyProgressRepository,
                claimRepository,
                playerProgressRepository,
                userRepository,
                economyService,
                objectMapper,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        userId = UUID.randomUUID();
        idempotencyKey = UUID.randomUUID();
        player = new PlayerProgress();
        player.setUserId(userId);
        player.setCredits(100L);
        player.setDiamonds(2L);
        dailyProgress = new DailyRewardProgress();
        dailyProgress.setUserId(userId);
    }

    @Test
    void status_shouldExposeFirstRewardForNewPlayer() {
        when(userRepository.existsById(userId)).thenReturn(true);
        when(dailyProgressRepository.findById(userId)).thenReturn(Optional.empty());

        var response = service.status(userId);

        assertTrue(response.available());
        assertEquals(1, response.cycleDay());
        assertEquals(new com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts(10, 0), response.reward());
        assertEquals(TODAY, response.serverDate());
    }

    @Test
    void status_shouldBeUnavailableAfterTodaysClaim() {
        dailyProgress.setCycleDay(4);
        dailyProgress.setLastClaimedDate(TODAY);
        when(userRepository.existsById(userId)).thenReturn(true);
        when(dailyProgressRepository.findById(userId))
                .thenReturn(Optional.of(dailyProgress));

        var response = service.status(userId);

        assertFalse(response.available());
        assertEquals(4, response.cycleDay());
        assertEquals(new com.resourcemagnate.app.economy.dto.WholeCurrencyAmounts(20, 0), response.reward());
    }

    @Test
    void claim_shouldGrantMixedRewardAndAdvanceCycle() {
        dailyProgress.setCycleDay(3);
        stubClaim();

        var response = service.claim(userId, idempotencyKey);

        assertEquals(3, response.cycleDay());
        assertEquals(15L, response.grantedCredits());
        assertEquals(115L, response.balance().credits());
        assertEquals(115L, player.getCredits());
        assertEquals(1L, response.grantedDiamonds());
        assertEquals(3L, response.balance().diamonds());
        assertEquals(4, response.nextCycleDay());
        assertEquals(TODAY, dailyProgress.getLastClaimedDate());
        assertEquals(1L, dailyProgress.getTotalClaims());
        verify(claimRepository).saveAndFlush(any(DailyRewardClaim.class));
        verify(economyService).recordCurrencyOperation(
                userId, LedgerOperationType.DAILY_REWARD, 15L, null, null, null, java.math.BigDecimal.valueOf(115), 3L);
        verify(economyService).recordDiamondOperation(
                userId, LedgerOperationType.DAILY_REWARD, 1L, java.math.BigDecimal.valueOf(115), 3L
        );
    }

    @Test
    void claim_shouldWrapDaySevenBackToDayOne() {
        dailyProgress.setCycleDay(7);
        stubClaim();

        var response = service.claim(userId, idempotencyKey);

        assertEquals(50L, response.grantedCredits());
        assertEquals(150L, response.balance().credits());
        assertEquals(5L, response.grantedDiamonds());
        assertEquals(1, response.nextCycleDay());
    }

    @Test
    void creditOnlyDayDoesNotCreateResourceStone() {
        dailyProgress.setCycleDay(1);
        stubClaim();
        var response = service.claim(userId, idempotencyKey);
        assertEquals(10L, response.grantedCredits());
        assertEquals(110L, response.balance().credits());
        assertEquals(0L, response.grantedDiamonds());
        assertEquals(2L, response.balance().diamonds());
        verify(economyService, never()).creditDiamonds(any(), any(Long.class));
        verify(economyService, never()).recordDiamondOperation(any(), any(), any(Long.class), any(java.math.BigDecimal.class), any(Long.class));
    }

    @Test
    void diamondOnlyDayDoesNotChangeCredits() {
        dailyProgress.setCycleDay(2);
        stubClaim();
        var response = service.claim(userId, idempotencyKey);
        assertEquals(0L, response.grantedCredits());
        assertEquals(100L, response.balance().credits());
        assertEquals(1L, response.grantedDiamonds());
        assertEquals(3L, response.balance().diamonds());
        verify(economyService, never()).creditCredits(any(), any(Long.class));
        verify(economyService, never()).recordCurrencyOperation(
                any(), any(), any(Long.class), any(), any(), any(), any(java.math.BigDecimal.class), any(Long.class));
    }

    @Test
    void calendarContainsOnlyCreditsAndDiamondsWithUnchangedWeeklyAmounts() {
        var catalog = new DailyRewardCatalog();
        long credits = 0, diamonds = 0;
        for (int day = 1; day <= 7; day++) {
            var reward = catalog.rewardFor(day);
            credits += reward.credits();
            diamonds += reward.diamonds();
        }
        assertEquals(120L, credits);
        assertEquals(11L, diamonds);
    }

    @Test
    void claim_shouldRejectSecondRewardOnSameServerDate() {
        dailyProgress.setLastClaimedDate(TODAY);
        stubClaim();

        BusinessException error = assertThrows(
                BusinessException.class,
                () -> service.claim(userId, idempotencyKey)
        );

        assertEquals("DAILY_REWARD_ALREADY_CLAIMED", error.getErrorCode());
        verify(economyService, never()).creditDiamonds(any(), any(Long.class));
        verify(economyService, never()).creditCredits(any(), any(Long.class));
        verify(claimRepository, never()).saveAndFlush(any());
    }

    @Test
    void claim_shouldReplayStoredResponseForSameKey() {
        var expected = new com.resourcemagnate.app.dailyreward.dto.DailyRewardClaimResponse(
                1,
                2,
                Instant.parse("2026-11-10T00:00:00Z"),
                10L,
                0L,
                new BalanceResponse(110L, 2L)
        );
        DailyRewardClaim saved = new DailyRewardClaim();
        saved.setUserId(userId);
        saved.setResponseJson(objectMapper.valueToTree(expected));
        when(claimRepository.findByIdempotencyKey(idempotencyKey))
                .thenReturn(Optional.of(saved));

        var replay = service.claim(userId, idempotencyKey);

        assertEquals(expected, replay);
        verify(playerProgressRepository, never()).findByUserIdForUpdate(any());
        verify(economyService, never()).creditCredits(any(), any(Long.class));
    }

    @Test
    void migratedHistoricalResponseIsReplayedWithoutRegrantingItsReward() throws Exception {
        var saved = new DailyRewardClaim();
        saved.setUserId(userId);
        saved.setResponseJson(objectMapper.readTree("""
                {"cycleDay":1,"grantedCredits":0,"grantedDiamonds":0,"balance":null,
                 "nextCycleDay":2,"nextAvailableAt":"2026-11-10T00:00:00Z"}
                """));
        when(claimRepository.findByIdempotencyKey(idempotencyKey)).thenReturn(Optional.of(saved));
        var replay = service.claim(userId, idempotencyKey);
        assertEquals(0L, replay.grantedCredits());
        assertEquals(0L, replay.grantedDiamonds());
        verify(economyService, never()).creditCredits(any(), any(Long.class));
        verify(economyService, never()).creditDiamonds(any(), any(Long.class));
    }

    private void stubClaim() {
        when(claimRepository.findByIdempotencyKey(idempotencyKey))
                .thenReturn(Optional.empty());
        when(userRepository.existsById(userId)).thenReturn(true);
        when(playerProgressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(player));
        when(dailyProgressRepository.findByUserIdForUpdate(userId))
                .thenReturn(Optional.of(dailyProgress));
    }

}
