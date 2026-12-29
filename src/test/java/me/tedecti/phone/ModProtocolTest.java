package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The same bytes are read in the tests of the mod. */
class ModProtocolTest {
    @Test
    void screensOfOthers() {
        UUID id = new UUID(1, 2);
        String hex = "0000000000000001" + "0000000000000002";
        assertEquals("0b01" + "0a" + "05dc", HexFormat.of().formatHex(ModProtocol.watch(true, 10, 1500)));
        assertEquals("12" + hex + "00000003" + "ffd8", HexFormat.of().formatHex(ModProtocol.screenPicture(id, new ModProtocol.ScreenPicture(3, new byte[]{-1, -40}))));
        assertEquals("13" + "00000003" + "05dc", HexFormat.of().formatHex(ModProtocol.screenAck(3, 1500)));
        assertEquals(new ModProtocol.Look(id), ModProtocol.read(HexFormat.of().parseHex("29" + hex)));
        assertEquals(new ModProtocol.Look(null), ModProtocol.read(HexFormat.of().parseHex("29" + "00".repeat(16))));
        assertEquals(new ModProtocol.ScreenAck(id, 3), ModProtocol.read(HexFormat.of().parseHex("13" + hex + "00000003")));
        assertEquals(3, ((ModProtocol.ScreenPicture) ModProtocol.read(HexFormat.of().parseHex("12" + "00000003"))).number());
    }

    @Test
    void notifications() {
        String card = "09" + "0000000000000001" + "0000000000000002" + "05" + "03426f62" + "026869";
        assertEquals(card, HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", null)));
        assertEquals(card + "0006" + "636861742f37", HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", "chat/7")));
    }
}
