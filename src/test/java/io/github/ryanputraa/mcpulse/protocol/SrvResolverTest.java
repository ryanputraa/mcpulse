package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SrvResolverTest {

    @Test
    void picksTheLowestPriorityThenTheHighestWeight() {
        assertEquals(Optional.of(new HostPort("b.example.net", 25570, true)), SrvResolver.pick(List.of(
                "20 100 25569 a.example.net.",
                "10 5 25571 c.example.net.",
                "10 50 25570 b.example.net.")));
    }

    @Test
    void aDotTargetMeansNoService() {
        assertEquals(Optional.empty(), SrvResolver.pick(List.of("0 0 0 .")));
        assertEquals(Optional.empty(), SrvResolver.pick(List.of("0 0 25565 .")));
    }

    @Test
    void skipsRecordsItCannotRead() {
        assertEquals(Optional.of(new HostPort("ok.example.net", 1, true)), SrvResolver.pick(List.of(
                "garbage",
                "1 2 notaport x.example.net.",
                "1 2 70000 y.example.net.",
                "5 0 1 ok.example.net")));
        assertEquals(Optional.empty(), SrvResolver.pick(List.of()));
    }
}
