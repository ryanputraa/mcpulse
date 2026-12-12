package io.github.ryanputraa.mcpulse.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.IOException;

/** Minecraft's variable-length integers: 7 bits a byte, least significant group first. */
public final class VarInt {
    private VarInt() {}

    public static void write(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }

    public static int read(DataInput in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            byte b = in.readByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        throw new ProbeException("VarInt is longer than 5 bytes");
    }

    public static int size(int value) {
        int bytes = 1;
        while ((value & ~0x7F) != 0) {
            value >>>= 7;
            bytes++;
        }
        return bytes;
    }
}
