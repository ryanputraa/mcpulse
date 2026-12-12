package io.github.ryanputraa.mcpulse.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class VarIntTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 127, 128, 255, 25565, 2097151, Integer.MAX_VALUE, -1, Integer.MIN_VALUE})
    void roundTrips(int value) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VarInt.write(out, value);
        assertEquals(VarInt.size(value), out.size());
        assertEquals(value, VarInt.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray()))));
    }

    @Test
    void matchesTheWikiExamples() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        VarInt.write(out, 25565);
        assertArrayEquals(new byte[] {(byte) 0xdd, (byte) 0xc7, 0x01}, out.toByteArray());
        out.reset();
        VarInt.write(out, -1);
        assertArrayEquals(new byte[] {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x0f}, out.toByteArray());
    }

    @Test
    void refusesOverlongValues() {
        byte[] six = {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x01};
        assertThrows(ProbeException.class, () -> VarInt.read(new DataInputStream(new ByteArrayInputStream(six))));
    }
}
