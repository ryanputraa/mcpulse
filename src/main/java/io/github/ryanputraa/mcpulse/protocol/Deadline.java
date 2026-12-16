package io.github.ryanputraa.mcpulse.protocol;

import java.net.SocketTimeoutException;
import java.time.Duration;

/**
 * A point in time a whole probe must finish by. Socket timeouts only bound a single read, so a
 * server that trickles one byte at a time could otherwise hold a probe open for far longer than
 * the timeout the user asked for.
 */
public final class Deadline {
    private final long endNanos;
    private final Duration budget;

    private Deadline(Duration budget) {
        this.budget = budget;
        this.endNanos = System.nanoTime() + budget.toNanos();
    }

    public static Deadline after(Duration budget) {
        if (budget.isNegative() || budget.isZero()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
        return new Deadline(budget);
    }

    /** The budget this deadline was made with. */
    public Duration budget() {
        return budget;
    }

    public Duration remaining() {
        return Duration.ofNanos(Math.max(0, endNanos - System.nanoTime()));
    }

    public boolean expired() {
        return endNanos - System.nanoTime() <= 0;
    }

    /** Milliseconds left, at least 1, for use as a socket timeout; throws once the time is up. */
    public int remainingMillis() throws SocketTimeoutException {
        long nanos = endNanos - System.nanoTime();
        if (nanos <= 0) {
            throw new SocketTimeoutException("deadline passed");
        }
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1, (nanos + 999_999) / 1_000_000));
    }

    /** "timed out after 5000 ms", in the words every client uses. */
    public ProbeException timedOut(Throwable cause) {
        return new ProbeException("timed out after " + budget.toMillis() + " ms", cause);
    }
}
