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

    /** The same bytes are read in the tests of the mod. */
    @Test
    void voicesAndTyping() {
        java.util.HexFormat hex = java.util.HexFormat.of();
        assertEquals("0c0000000000000005" + "00000009" + "00000002" + "0a0b", hex.formatHex(ModProtocol.voice(5, 9, 2, new byte[]{10, 11})));
        assertEquals("0d0000000000000007" + "00000000000000010000000000000002" + "02" + "03426f62", hex.formatHex(ModProtocol.typing(7, new java.util.UUID(1, 2), "Bob", 2)));
        assertEquals(new ModProtocol.VoiceWant(5, 2), ModProtocol.read(hex.parseHex("2a000000000000000500000002")));
        assertEquals(new ModProtocol.Types(1, 7), ModProtocol.read(hex.parseHex("2b010000000000000007")));
        assertEquals(null, ModProtocol.read(hex.parseHex("2b030000000000000007")));
    }

    @Test
    void notifications() {
        String card = "09" + "0000000000000001" + "0000000000000002" + "05" + "03426f62" + "026869";
        assertEquals(card, HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", null)));
        assertEquals(card + "0006" + "636861742f37", HexFormat.of().formatHex(ModProtocol.notify(new UUID(1, 2), 5, "Bob", "hi", "chat/7")));
    }

    /** The same bytes are in the tests of the mod. */
    @Test
    void chests() {
        HexFormat hex = HexFormat.of();
        ModProtocol.ChestPlace place = new ModProtocol.ChestPlace("a:b", 1, -2, 3);
        String at = "03613a62" + "00000001" + "fffffffe" + "00000003";
        assertEquals(new ModProtocol.ChestLink(true, place), ModProtocol.read(hex.parseHex("2c01" + at)));
        assertEquals(new ModProtocol.ChestsWant(java.util.List.of(place, place)), ModProtocol.read(hex.parseHex("2d02" + at + at)));
        assertEquals(null, ModProtocol.read(hex.parseHex("2d02" + at)));
        assertEquals(null, ModProtocol.read(hex.parseHex("2d21" + at.repeat(33))));
        assertEquals("0e02" + at + "01" + "0001" + "036d3a73" + "00000046" + at + "00" + "0000", hex.formatHex(ModProtocol.chests(java.util.List.of(
            new ModProtocol.Chest(place, 1, java.util.Map.of("m:s", 70)), new ModProtocol.Chest(place, 0, java.util.Map.of())))));
        assertEquals("0f02" + at, hex.formatHex(ModProtocol.chestAnswer(2, place)));
    }
}
