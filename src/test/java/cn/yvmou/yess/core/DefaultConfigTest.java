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
