package com.resourcemagnate.app.game;

public final class BlockProgression {

    private BlockProgression() {
    }

    /**
     * Selects the next block by the number of blocks already destroyed.
     */
    public static String typeCode(long blocksBroken) {
        if (blocksBroken >= 50) {
            return "netherite";
        }
        if (blocksBroken >= 30) {
            return "diamond";
        }
        if (blocksBroken >= 15) {
            return "gold";
        }
        if (blocksBroken >= 5) {
            return "iron";
        }
        return "stone";
    }

    /** Number of full blocks before the next type unlocks; the last tier is unbounded. */
    public static long blocksUntilNextType(long blocksBroken) {
        if (blocksBroken < 5) return 5 - blocksBroken;
        if (blocksBroken < 15) return 15 - blocksBroken;
        if (blocksBroken < 30) return 30 - blocksBroken;
        if (blocksBroken < 50) return 50 - blocksBroken;
        return Long.MAX_VALUE;
    }
}
