package com.resourcemagnate.app;

import com.resourcemagnate.app.game.BlockDamageCalculator;
import com.resourcemagnate.app.game.BlockProgression;
import com.resourcemagnate.app.game.model.BlockRarity;
import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.model.CurrentBlock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class BlockDamageCalculatorTest {
    private Map<String, BlockType> types() {
        Map<String, BlockType> types = new HashMap<>();
        String[] codes = {"stone", "iron", "gold", "diamond", "netherite"};
        int[] hp = {10, 25, 50, 100, 250};
        for (int i = 0; i < codes.length; i++) {
            BlockType type = new BlockType();
            type.setCode(codes[i]);
            type.setRarity(BlockRarity.values()[i]);
            type.setMaxHp(hp[i]);
            type.setRewardCredits((long) hp[i]);
            type.setRewardDiamonds("diamond".equals(codes[i]) ? 1L : 0L);
            types.put(codes[i], type);
        }
        return types;
    }

    private CurrentBlock block(BlockType type, int hp) {
        CurrentBlock block = new CurrentBlock();
        block.setBlockType(type);
        block.setMaxHp(type.getMaxHp());
        block.setCurrentHp(hp);
        return block;
    }

    @Test
    void oneRemainingHpTransfersAllOtherDamageAndSumsDrops() {
        var types = types();
        CurrentBlock current = block(types.get("stone"), 1);
        var result = BlockDamageCalculator.calculate(current, 0, 50, types::get);
        assertEquals(5L, result.destroyed());
        assertEquals("iron", result.type().getCode());
        assertEquals(16, result.currentHp());
        assertEquals(50L, result.credits());
        assertEquals(0L, result.diamonds());
        assertEquals(1, current.getCurrentHp(), "calculation must not mutate persisted state");
    }

    @Test
    void everyUnlockIsAppliedInsideTheSameBatch() {
        var types = types();
        for (long before : new long[]{4, 14, 29, 49}) {
            BlockType old = types.get(BlockProgression.typeCode(before));
            BlockType next = types.get(BlockProgression.typeCode(before + 1));
            long damage = 1L + next.getMaxHp() + 3;
            var result = BlockDamageCalculator.calculate(block(old, 1), before, damage, types::get);
            assertEquals(2L, result.destroyed());
            assertEquals(next.getCode(), result.type().getCode());
            assertEquals(next.getMaxHp() - 3, result.currentHp());
            assertEquals(damage, result.credits());
            assertEquals(old.getRewardDiamonds() + next.getRewardDiamonds(), result.diamonds());
        }
    }

    @Test
    void crossesAllTiersAndStopsAtTheCorrectPartialBlock() {
        var types = types();
        var result = BlockDamageCalculator.calculate(block(types.get("stone"), 10), 0, 3557, types::get);
        assertEquals(52L, result.destroyed());
        assertEquals("netherite", result.type().getCode());
        assertEquals(243, result.currentHp());
        assertEquals(3557L, result.credits());
        assertEquals(20L, result.diamonds());
    }

    @Test
    void exactKillReturnsTheNextFullBlockAndNoExtraReward() {
        var types = types();
        var result = BlockDamageCalculator.calculate(block(types.get("stone"), 10), 4, 10, types::get);
        assertEquals(1L, result.destroyed());
        assertEquals("iron", result.type().getCode());
        assertEquals(25, result.currentHp());
        assertEquals(10L, result.credits());
        assertEquals(0L, result.diamonds());
    }

    @Test
    void proportionalRewardsAreRoundedPerDamagedBlockWithoutRepeatedMultipliers() {
        var types = types();
        types.get("stone").setRewardCredits(3L);
        var result = BlockDamageCalculator.calculate(block(types.get("stone"), 4), 0, 9, types::get);
        assertEquals(4L, result.credits()); // ceil(4*3/10) + ceil(5*3/10)
        assertEquals(5, result.currentHp());
        assertEquals(0L, result.diamonds());
    }

    @Test
    void sumsDiamondRewardsAcrossDifferentBlockTypes() {
        var types = types();
        types.values().forEach(type -> type.setRewardDiamonds(2L));
        var result = BlockDamageCalculator.calculate(block(types.get("stone"), 10), 0, 3557, types::get);
        assertEquals(104L, result.diamonds());
    }

    @Test
    void diamondsStillAccrueWhenCreditRewardIsZero() {
        var types = types();
        types.values().forEach(type -> type.setRewardCredits(0L));
        var result = BlockDamageCalculator.calculate(block(types.get("diamond"), 100), 30, 300, types::get);
        assertEquals(0L, result.credits());
        assertEquals(3L, result.destroyed());
        assertEquals(3L, result.diamonds());
    }

    @Test
    void hugeDamageProcessesBillionsOfBlocksWithoutABlockByBlockLoop() {
        var types = types();
        types.get("netherite").setRewardDiamonds(1L);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            var result = BlockDamageCalculator.calculate(
                    block(types.get("netherite"), 250), 50, 1_000_000_000_000L, types::get);
            assertEquals(4_000_000_000L, result.destroyed());
            assertEquals(1_000_000_000_000L, result.credits());
            assertEquals(4_000_000_000L, result.diamonds());
            assertEquals(250, result.currentHp());
            assertTrue(result.rewards().size() <= 2);
        });
    }

    @Test
    void overflowAndInvalidConfigurationFailInsteadOfSilentlyDroppingDamage() {
        var types = types();
        types.get("stone").setRewardCredits(Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> BlockDamageCalculator.calculate(
                block(types.get("stone"), 10), 0, 20, types::get));
        types.get("iron").setMaxHp(0);
        assertThrows(IllegalStateException.class, () -> BlockDamageCalculator.calculate(
                block(types.get("stone"), 10), 4, 10, types::get));
        assertThrows(IllegalStateException.class, () -> BlockDamageCalculator.calculate(
                block(types.get("stone"), 0), 0, 10, types::get));
    }

    @Test
    void bulkCalculationMatchesSimplePerBlockReferenceForRandomBudgets() {
        var types = types();
        long reward = 3;
        for (String code : new String[]{"stone", "iron", "gold", "diamond", "netherite"}) {
            types.get(code).setRewardCredits(reward);
            reward += 7;
        }
        Random random = new Random(20261205L);
        for (int sample = 0; sample < 500; sample++) {
            long before = random.nextInt(80);
            BlockType initial = types.get(BlockProgression.typeCode(before));
            int hp = 1 + random.nextInt(initial.getMaxHp());
            long damage = 1 + random.nextInt(20_000);
            var actual = BlockDamageCalculator.calculate(block(initial, hp), before, damage, types::get);
            BlockType type = initial;
            long credits = 0, destroyed = 0, remaining = damage;
            long diamonds = 0;
            while (remaining > 0) {
                long used = Math.min(remaining, hp);
                credits += (used * type.getRewardCredits() + type.getMaxHp() - 1) / type.getMaxHp();
                hp -= (int) used;
                remaining -= used;
                if (hp == 0) {
                    diamonds += type.getRewardDiamonds();
                    destroyed++;
                    type = types.get(BlockProgression.typeCode(before + destroyed));
                    hp = type.getMaxHp();
                }
            }
            assertEquals(credits, actual.credits(), "sample " + sample);
            assertEquals(destroyed, actual.destroyed(), "sample " + sample);
            assertEquals(type.getCode(), actual.type().getCode(), "sample " + sample);
            assertEquals(hp, actual.currentHp(), "sample " + sample);
            assertEquals(diamonds, actual.diamonds(), "sample " + sample);
        }
    }
}
