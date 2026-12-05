package com.resourcemagnate.app.game;

import com.resourcemagnate.app.game.model.BlockType;
import com.resourcemagnate.app.game.model.CurrentBlock;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Spends the entire batch damage budget, including damage left after a kill.
 * Full blocks of one progression tier are calculated in bulk, not one by one.
 * No database or player state is mutated while preparing the result.
 */
public final class BlockDamageCalculator {
    private BlockDamageCalculator() {}

    public record Reward(String blockCode, long credits, String resourceCode, long resourceAmount) {}

    public record Result(BlockType type, int currentHp, int maxHp, long destroyed,
                         long credits, Map<String, Long> resources, List<Reward> rewards) {}

    public static Result calculate(CurrentBlock current, long brokenBefore, long damage,
                                   Function<String, BlockType> types) {
        if (damage <= 0 || brokenBefore < 0 || current.getCurrentHp() == null
                || current.getMaxHp() == null || current.getCurrentHp() <= 0
                || current.getCurrentHp() > current.getMaxHp()) {
            throw new IllegalStateException("Invalid block damage state");
        }
        BlockType type = current.getBlockType();
        validate(type);
        Rewards rewards = new Rewards();
        int hp = current.getCurrentHp();
        long used = Math.min(damage, hp);
        long destroyed = used == hp ? 1 : 0;
        rewards.add(type, creditForDamage(type, used), destroyed);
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
                rewards.add(type, creditForDamage(type, damage), 0);
                hp -= (int) damage;
                break;
            }
            long brokenSoFar = Math.addExact(brokenBefore, destroyed);
            long count = Math.min(wholeBlocks, BlockProgression.blocksUntilNextType(brokenSoFar));
            rewards.add(type, Math.multiplyExact(count, rewardCredits(type)), count);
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
                || (type.getRewardAmount() != null && type.getRewardAmount() < 0)) {
            throw new IllegalStateException("Invalid block configuration");
        }
    }

    private static long creditForDamage(BlockType type, long damage) {
        // Exact ceil(damage * reward / maxHp), without floating-point rounding
        // or overflowing an intermediate multiplication.
        BigInteger hp = BigInteger.valueOf(type.getMaxHp());
        return BigInteger.valueOf(damage).multiply(BigInteger.valueOf(rewardCredits(type)))
                .add(hp.subtract(BigInteger.ONE)).divide(hp).longValueExact();
    }

    private static final class Rewards {
        private long credits;
        private final Map<String, Long> resources = new HashMap<>();
        private final List<Reward> entries = new ArrayList<>();

        void add(BlockType type, long creditAmount, long destroyed) {
            String code = type.getRewardResource();
            long amount = code == null || code.isBlank() || type.getRewardAmount() == null
                    ? 0 : Math.multiplyExact(destroyed, (long) type.getRewardAmount());
            credits = Math.addExact(credits, creditAmount);
            if (amount > 0) resources.merge(code, amount, Math::addExact);
            if (creditAmount > 0 || amount > 0) {
                entries.add(new Reward(type.getCode(), creditAmount, code, amount));
            }
        }

        Result result(BlockType type, int hp, int maxHp, long destroyed) {
            return new Result(type, hp, maxHp, destroyed, credits,
                    Map.copyOf(resources), List.copyOf(entries));
        }
    }
}
