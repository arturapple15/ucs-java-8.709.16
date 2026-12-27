package com.ucs.server.testsupport;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/** Deterministic Unix-seconds clock for village/persistence tests. */
public final class MutableClock implements LongSupplier {

    private final AtomicLong seconds;

    public MutableClock(long initialSeconds) {
        this.seconds = new AtomicLong(initialSeconds);
    }

    @Override
    public long getAsLong() {
        return seconds.get();
    }

    public void set(long newSeconds) {
        seconds.set(newSeconds);
    }

    public void advance(long deltaSeconds) {
        seconds.addAndGet(deltaSeconds);
    }
}
