package cn.yvmou.yess.core;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultConfigTest {

    @Test
    void allEighteenModulesExistAndDefaultToFalse() throws IOException {
        YamlConfiguration yaml = loadResourceYaml("config.yml");
        assertNotNull(yaml.getConfigurationSection("modules"), "config.yml must define modules section");

        assertEquals(18, ModuleIds.ALL.size(), "Expected exactly 18 official modules");
        for (String id : ModuleIds.ALL) {
            assertTrue(yaml.contains("modules." + id), "config.yml missing module toggle: " + id);
            assertFalse(yaml.getBoolean("modules." + id, true), "Module must default to false: " + id);
        }

        CoreConfig core = CoreConfig.from(yaml);
        assertEquals("survival-1", core.serverId());
        assertEquals("zh_CN", core.language());
        assertFalse(core.crossServer().enabled());
        assertEquals("none", core.crossServer().normalizedTransport());
        for (String id : ModuleIds.ALL) {
            assertFalse(core.isModuleEnabled(id), "CoreConfig module must default to false: " + id);
        }
    }

    @Test
    void coreResourceFilesHaveNoUtf8BomAndValidYaml() throws IOException {
        String[] resources = {
                "config.yml",
                "lang/messages_zh_CN.yml",
                "lang/messages_en_US.yml"
        };
        for (String path : resources) {
            byte[] bytes = readResourceBytes(path);
            assertTrue(bytes.length > 0, "Resource must not be empty: " + path);
            if (bytes.length >= 3) {
                boolean hasBom = (bytes[0] & 0xFF) == 0xEF
                        && (bytes[1] & 0xFF) == 0xBB
                        && (bytes[2] & 0xFF) == 0xBF;
                assertFalse(hasBom, "Resource must be UTF-8 without BOM: " + path);
            }
            YamlConfiguration yaml = loadResourceYaml(path);
            assertFalse(yaml.getKeys(true).isEmpty(), "YAML must parse with keys: " + path);
        }
    }

    @Test
    void chineseAndEnglishLangFilesHaveMatchingCoreKeys() throws IOException {
        YamlConfiguration zh = loadResourceYaml("lang/messages_zh_CN.yml");
        YamlConfiguration en = loadResourceYaml("lang/messages_en_US.yml");
        for (String key : zh.getKeys(true)) {
            if (zh.isString(key)) {
                assertTrue(en.isString(key), "messages_en_US.yml missing key: " + key);
            }
        }
        for (String key : en.getKeys(true)) {
            if (en.isString(key)) {
                assertTrue(zh.isString(key), "messages_zh_CN.yml missing key: " + key);
            }
        }
        assertTrue(zh.isString("teleport.warmup-title"), "messages_zh_CN.yml missing teleport.warmup-title");
        assertTrue(zh.isString("teleport.warmup-subtitle"), "messages_zh_CN.yml missing teleport.warmup-subtitle");
        assertTrue(en.isString("teleport.warmup-title"), "messages_en_US.yml missing teleport.warmup-title");
        assertTrue(en.isString("teleport.warmup-subtitle"), "messages_en_US.yml missing teleport.warmup-subtitle");
    }

    @Test
    void teleportConfigParsesWarmupDisplayModesAndDefaultSounds() throws IOException {
        YamlConfiguration yaml = loadResourceYaml("config.yml");
        CoreConfig core = CoreConfig.from(yaml);
        CoreConfig.TeleportSettings tp = core.teleport();

        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, tp.warmupDisplay());
        assertTrue(tp.sounds().enabled());
        assertEquals("block.note_block.banjo", tp.sounds().warmupTick().sound());
        assertEquals("entity.enderman.teleport", tp.sounds().complete().sound());
        assertEquals("entity.item.break", tp.sounds().cancelled().sound());
        assertEquals("entity.experience_orb.pickup", tp.sounds().tpaRequest().sound());
        assertTrue(tp.sounds().warmupTick().isPlayable());
        assertTrue(tp.sounds().complete().isPlayable());
        assertTrue(tp.sounds().cancelled().isPlayable());
        assertTrue(tp.sounds().tpaRequest().isPlayable());

        // 校验 5 种 warmup-display 枚举解析（含大小写、连字符、无分隔与非法值回退）
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse("ACTION_BAR"));
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse("action-bar"));
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse("actionbar"));
        assertEquals(CoreConfig.WarmupDisplayMode.TITLE, CoreConfig.WarmupDisplayMode.parse("title"));
        assertEquals(CoreConfig.WarmupDisplayMode.SUBTITLE, CoreConfig.WarmupDisplayMode.parse("SUBTITLE"));
        assertEquals(CoreConfig.WarmupDisplayMode.CHAT, CoreConfig.WarmupDisplayMode.parse("Chat"));
        assertEquals(CoreConfig.WarmupDisplayMode.NONE, CoreConfig.WarmupDisplayMode.parse("none"));
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse("unknown_mode"));
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse(" "));
        assertEquals(CoreConfig.WarmupDisplayMode.ACTION_BAR, CoreConfig.WarmupDisplayMode.parse(null));

        // 校验自定义音效简写、name 兼容键与禁用/空串静音
        YamlConfiguration custom = new YamlConfiguration();
        custom.set("teleport.warmup-display", "TITLE");
        custom.set("teleport.sounds.enabled", true);
        custom.set("teleport.sounds.warmup-tick", "BLOCK_NOTE_BLOCK_BANJO");
        custom.set("teleport.sounds.complete.name", "entity.player.levelup");
        custom.set("teleport.sounds.complete.volume", 1.2);
        custom.set("teleport.sounds.complete.pitch", 1.5);
        custom.set("teleport.sounds.cancelled.sound", "");
        custom.set("teleport.sounds.tpa-request.enabled", false);

        CoreConfig customCfg = CoreConfig.from(custom);
        assertEquals(CoreConfig.WarmupDisplayMode.TITLE, customCfg.teleport().warmupDisplay());
        assertEquals("BLOCK_NOTE_BLOCK_BANJO", customCfg.teleport().sounds().warmupTick().sound());
        assertEquals("entity.player.levelup", customCfg.teleport().sounds().complete().sound());
        assertEquals(1.2f, customCfg.teleport().sounds().complete().volume(), 1e-4f);
        assertEquals(1.5f, customCfg.teleport().sounds().complete().pitch(), 1e-4f);
        assertFalse(customCfg.teleport().sounds().cancelled().isPlayable());
        assertFalse(customCfg.teleport().sounds().tpaRequest().isPlayable());
    }

    private static YamlConfiguration loadResourceYaml(String path) throws IOException {
        try (InputStream in = DefaultConfigTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        }
    }

    private static byte[] readResourceBytes(String path) throws IOException {
        try (InputStream in = DefaultConfigTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            return in.readAllBytes();
        }
    }
}
