package dev.observatory.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ScanFailuresTest {
    @AfterEach
    void reset() { ScanFailures.reset(); }

    @Test
    void periodicRetriesLogOnlyTheFirstFailure() {
        ScanFailures.reset();
        assertTrue(ScanFailures.report("terrain scan", "example:block", new IllegalStateException()));
        assertFalse(ScanFailures.report("terrain scan", "example:block", new IllegalStateException()));
        assertTrue(ScanFailures.report("terrain scan", "example:block", new NullPointerException()),
                "A different failure type from the same block is a new problem");
    }

    @Test
    void rememberedSignaturesStayBounded() {
        ScanFailures.reset();
        int logged = 0;
        for (int index = 0; index < 10_000; index++) {
            if (ScanFailures.report("terrain scan", "example:block_" + index, new IllegalStateException())) logged++;
        }
        assertTrue(logged <= 256, "A pack full of failing blocks must not grow memory without bound");
    }
}
