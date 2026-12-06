package com.resourcemagnate.app;

import java.math.BigDecimal;

/** Exact numeric comparison, independent of PostgreSQL's preserved decimal scale. */
public final class DecimalAssertions {
    private DecimalAssertions() {}

    public static void assertEquals(long expected, BigDecimal actual) {
        assertEquals(BigDecimal.valueOf(expected), actual, null);
    }

    public static void assertEquals(long expected, BigDecimal actual, String message) {
        assertEquals(BigDecimal.valueOf(expected), actual, message);
    }

    public static void assertEquals(String expected, BigDecimal actual) {
        assertEquals(new BigDecimal(expected), actual, null);
    }

    public static void assertEquals(BigDecimal expected, BigDecimal actual) {
        assertEquals(expected, actual, null);
    }

    public static void assertEquals(BigDecimal expected, BigDecimal actual, String message) {
        org.junit.jupiter.api.Assertions.assertNotNull(actual, message);
        org.junit.jupiter.api.Assertions.assertTrue(expected.compareTo(actual) == 0,
                () -> (message == null ? "" : message + ": ") + "expected " + expected + ", got " + actual);
    }
}
