package cn.yvmou.yess.sync;

import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.papi.PlaceholderRegistry;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CrossServerMessageTest {

    @Test
    void serializeAndDeserializeTargetedMessageWithTypedPayloads() {
        UUID playerId = UUID.randomUUID();
        ServerLocation loc = new ServerLocation("survival-2", "world_nether", 123.5, 64.0, -88.25, 90.0f, -15.5f);

        CrossServerMessage original = CrossServerMessage.builder("survival-1", "tpa", "request")
                .targetServer("survival-2")
                .put("sender", playerId)
                .put("senderName", "Steve")
                .put("count", 3)
                .put("cost", 12.5)
                .put("here", true)
                .put("location", loc)
                .build();

        String json = original.toJson();
        CrossServerMessage decoded = CrossServerMessage.fromJson(json);

        assertEquals(original.id(), decoded.id());
        assertEquals("survival-1", decoded.sourceServer());
        assertEquals("survival-2", decoded.targetServer());
        assertFalse(decoded.isBroadcast());
        assertTrue(decoded.isAddressedTo("survival-2"));
        assertFalse(decoded.isAddressedTo("survival-1"));
        assertEquals("tpa", decoded.module());
        assertEquals("request", decoded.action());
        assertEquals(playerId, decoded.getUuid("sender"));
        assertEquals("Steve", decoded.getString("senderName"));
        assertEquals(3, decoded.getInt("count", 0));
        assertEquals(12.5, decoded.getDouble("cost", 0.0), 1e-6);
        assertTrue(decoded.getBoolean("here", false));
        assertEquals(loc, decoded.getLocation("location"));
        assertEquals(original.timestamp(), decoded.timestamp());
    }

    @Test
    void broadcastMessageMatchesAnyServer() {
        CrossServerMessage msg = CrossServerMessage.builder("lobby", "announcement", "broadcast")
                .put("text", "<gold>维护通知</gold>")
                .build();

        CrossServerMessage decoded = CrossServerMessage.fromJson(msg.toJson());
        assertTrue(decoded.isBroadcast());
        assertNull(decoded.targetServer());
        assertTrue(decoded.isAddressedTo("survival-1"));
        assertTrue(decoded.isAddressedTo("survival-2"));
        assertEquals("<gold>维护通知</gold>", decoded.getString("text"));
    }

    @Test
    void invalidJsonThrowsIllegalArgument() {
        assertThrows(IllegalArgumentException.class, () -> CrossServerMessage.fromJson("{\"module\":\"chat\"}"));
        assertThrows(IllegalArgumentException.class, () -> CrossServerMessage.fromJson("[]"));
    }

    @Test
    void serverLocationAndPlaytimeFormatting() {
        ServerLocation a = new ServerLocation("s1", "world", 10.2, 64.0, 20.8, 0f, 0f);
        ServerLocation b = new ServerLocation("s1", "world", 13.2, 68.0, 20.8, 0f, 0f);
        assertEquals(25.0, a.distanceSquared(b), 1e-6);
        assertEquals(10.5, a.centeredBlock().x(), 1e-6);
        assertEquals(20.5, a.centeredBlock().z(), 1e-6);
        assertEquals(a, ServerLocation.fromJson(a.toJson()));

        assertEquals("45s", PlayerProfile.formatPlaytime(45));
        assertEquals("5m", PlayerProfile.formatPlaytime(300));
        assertEquals("2h 5m", PlayerProfile.formatPlaytime(7500));
        assertEquals("1d 2h 5m", PlayerProfile.formatPlaytime(86400 + 7500));
    }

    @Test
    void placeholderRegistrySupportsExactPrefixAndModuleCleanup() {
        PlaceholderRegistry registry = new PlaceholderRegistry();
        registry.registerExact("player-utility", "glow_status", p -> "on");
        registry.registerPrefix("kit", "kit_cooldown_", (p, suffix) -> suffix + ":30s");

        assertEquals("on", registry.resolve(null, "glow_status"));
        assertEquals("on", registry.resolve(null, "GLOW_STATUS"));
        assertEquals("vip:30s", registry.resolve(null, "kit_cooldown_vip"));
        assertNull(registry.resolve(null, "unknown_key"));

        assertEquals(1, registry.unregisterByOwner("player-utility"));
        assertNull(registry.resolve(null, "glow_status"));
        assertNotNull(registry.resolve(null, "kit_cooldown_vip"));
    }
}
