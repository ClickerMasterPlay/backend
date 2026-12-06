package com.resourcemagnate.app.game;

import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.model.CurrentBlock;

import java.math.BigDecimal;
import com.resourcemagnate.app.economy.Credits;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Spends the entire batch damage budget, including damage left after a kill.
 * Full blocks of one progression tier are calculated in bulk, not one by one.
 * No database or player state is mutated while preparing the result.
 */
public final class BlockDamageCalculator {
    private BlockDamageCalculator() {}

    public record Reward(String blockCode, BigDecimal credits, long diamonds) {}

    public record Result(BlockType type, int currentHp, int maxHp, long destroyed,
                          BigDecimal credits, long diamonds, List<Reward> rewards) {}

    public static Result calculate(CurrentBlock current, long brokenBefore, long damage,
                                   Function<String, BlockType> types) {
        return calculate(current, brokenBefore, damage, BigDecimal.valueOf(damage), types);
    }

    public static Result calculate(CurrentBlock current, long brokenBefore, long damage,
                                   BigDecimal creditDamage, Function<String, BlockType> types) {
        if (damage <= 0 || brokenBefore < 0 || current.getCurrentHp() == null
                || current.getMaxHp() == null || current.getCurrentHp() <= 0
                || current.getCurrentHp() > current.getMaxHp() || creditDamage == null
                || creditDamage.signum() <= 0) {
            throw new IllegalStateException("Invalid block damage state");
        }
        BlockType type = current.getBlockType();
        validate(type);
        Rewards rewards = new Rewards(damage, creditDamage);
        int hp = current.getCurrentHp();
        long used = Math.min(damage, hp);
        long destroyed = used == hp ? 1 : 0;
        rewards.add(type, used, destroyed);
        damage -= used;
        hp -= (int) used;
        if (destroyed == 0) {
            return rewards.result(type, hp, current.getMaxHp(), 0);
        }

        // Even an exact kill issues the next full block.
        type = nextType(types, brokenBefore, destroyed);
        hp = type.getMaxHp();
        while (damage > 0) {
            long wholeBlocks = damage / hp;
            if (wholeBlocks == 0) {
                rewards.add(type, damage, 0);
                hp -= (int) damage;
                break;
            }
            long brokenSoFar = Math.addExact(brokenBefore, destroyed);
            long count = Math.min(wholeBlocks, BlockProgression.blocksUntilNextType(brokenSoFar));
            rewards.add(type, Math.multiplyExact(count, (long) hp), count);
            damage -= Math.multiplyExact(count, (long) hp);
            destroyed = Math.addExact(destroyed, count);
            type = nextType(types, brokenBefore, destroyed);
            hp = type.getMaxHp();
        }
        return rewards.result(type, hp, type.getMaxHp(), destroyed);
    }

    private static BlockType nextType(Function<String, BlockType> types, long before, long destroyed) {
        BlockType type = types.apply(BlockProgression.typeCode(Math.addExact(before, destroyed)));
        validate(type);
        return type;
    }

    private static long rewardCredits(BlockType type) {
        return type.getRewardCredits() == null ? 0 : type.getRewardCredits();
    }

    private static void validate(BlockType type) {
        if (type == null || type.getMaxHp() == null || type.getMaxHp() <= 0
                || rewardCredits(type) < 0
                || type.getRewardDiamonds() == null || type.getRewardDiamonds() < 0) {
            throw new IllegalStateException("Invalid block configuration");
        }
    }

    private static BigDecimal creditForDamage(BlockType type, BigDecimal damage) {
        // All configured HP denominators have finite decimal ratios. Never ceil
        // or silently round a reward; an invalid non-terminating configuration fails.
        return damage.multiply(BigDecimal.valueOf(rewardCredits(type)))
                .divide(BigDecimal.valueOf(type.getMaxHp()));
    }

    private static final class Rewards {
        private BigDecimal credits = BigDecimal.ZERO;
        private BigDecimal remainingCreditDamage;
        private long remainingDamage;
        private long diamonds;
        private final List<Reward> entries = new ArrayList<>();

        Rewards(long damage, BigDecimal creditDamage) {
            remainingDamage = damage;
            remainingCreditDamage = creditDamage;
        }

        void add(BlockType type, long usedDamage, long destroyed) {
            // Spend raw damage in block order. The final ceil-only HP damage
            // earns no credits, including when it destroys the last touched block.
            BigDecimal creditedDamage = usedDamage == remainingDamage ? remainingCreditDamage
                    : remainingCreditDamage.min(BigDecimal.valueOf(usedDamage));
            remainingCreditDamage = remainingCreditDamage.subtract(creditedDamage);
            remainingDamage -= usedDamage;
            BigDecimal creditAmount = creditForDamage(type, creditedDamage);
            long amount = Math.multiplyExact(destroyed, type.getRewardDiamonds());
            credits = credits.add(creditAmount);
            diamonds = Math.addExact(diamonds, amount);
            if (creditAmount.signum() > 0 || amount > 0) {
                entries.add(new Reward(type.getCode(), Credits.normalize(creditAmount), amount));
            }
        }

        Result result(BlockType type, int hp, int maxHp, long destroyed) {
            return new Result(type, hp, maxHp, destroyed, Credits.normalize(credits),
                    diamonds, List.copyOf(entries));
        }
    }
}
