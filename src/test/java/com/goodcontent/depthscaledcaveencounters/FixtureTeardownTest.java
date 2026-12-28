package com.goodcontent.depthscaledcaveencounters;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FixtureTeardownTest {
    @Test void reversesPartialAcquisitionAndPreservesTheOriginalError() {
        var actions = new FixtureTeardown.Actions();
        var ran = new ArrayList<String>();
        var original = new IllegalStateException("fixture failed");
        var release = new IllegalArgumentException("later cleanup failed");
        actions.add(() -> ran.add("first"));
        actions.add(() -> { ran.add("second"); throw release; });
        actions.add(() -> ran.add("third"));
        assertSame(original, actions.close(original));
        assertArrayEquals(new Throwable[]{release}, original.getSuppressed());
        assertEquals(List.of("third", "second", "first"), ran);
        assertNull(actions.close(null));
        assertEquals(3, ran.size());
        assertThrows(IllegalStateException.class, () -> actions.add(ran::clear));
    }

    @Test void aCleanupErrorPreventsSuccessAndDoesNotSkipTheRemainingActions() {
        var actions = new FixtureTeardown.Actions();
        var early = new IllegalStateException("first acquired");
        var late = new AssertionError("last acquired");
        actions.add(() -> { throw early; });
        actions.add(() -> { throw late; });
        assertSame(late, actions.close(null));
        assertArrayEquals(new Throwable[]{early}, late.getSuppressed());
    }
}
