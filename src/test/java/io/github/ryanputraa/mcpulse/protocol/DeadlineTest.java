package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class DeadlineTest {

    @Test
    void countsDown() throws Exception {
        Deadline d = Deadline.after(Duration.ofSeconds(10));
        assertFalse(d.expired());
        assertTrue(d.remainingMillis() > 9000 && d.remainingMillis() <= 10_000);
        assertEquals(Duration.ofSeconds(10), d.budget());
        assertEquals("timed out after 10000 ms", d.timedOut(null).getMessage());
    }

    @Test
    void throwsOnceTheTimeIsUp() throws Exception {
        Deadline d = Deadline.after(Duration.ofNanos(1));
        Thread.sleep(2);
        assertTrue(d.expired());
        assertEquals(Duration.ZERO, d.remaining());
        assertThrows(SocketTimeoutException.class, d::remainingMillis);
    }

    @Test
    void needsAPositiveBudget() {
        assertThrows(IllegalArgumentException.class, () -> Deadline.after(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> Deadline.after(Duration.ofSeconds(-1)));
    }
}
