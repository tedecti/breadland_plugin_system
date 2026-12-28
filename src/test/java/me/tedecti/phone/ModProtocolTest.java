package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The same bytes are read in the tests of the mod. */
class ModProtocolTest {
    @Test
    void notifications() {
        String card = "09" + "0000000000000001" + "0000000000000002" + "05" + "03426f62" + "026869";
        assertEquals(card, HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", null)));
        assertEquals(card + "0006" + "636861742f37", HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", "chat/7")));
    }
}
