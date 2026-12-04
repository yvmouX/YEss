package cn.yvmou.yess.module.kit;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 礼包物品数组 Base64 编解码器。
 * <p>
 * 生产环境（Paper / Folia / Canvas）优先使用原生 {@link ItemStack#serializeItemsAsBytes(ItemStack[])}
 * 与 {@link ItemStack#deserializeItemsFromBytes(byte[])} 进行无损二进制序列化并转 Base64 存储；
 * 仅当运行于未实现该方法的测试 Mock 环境时，自动降级为带明确前缀的 Bukkit YAML Base64 编码以确保单测可完整往返校验。
 * </p>
 */
public final class KitItemSerializer {

    private static final String YAML_FALLBACK_PREFIX = "YESS_YAML_V1:";

    private KitItemSerializer() {
    }

    @NotNull
    public static String serializeToBase64(@Nullable ItemStack[] items) {
        if (items == null || items.length == 0) {
            return "";
        }
        boolean hasAny = false;
        ItemStack[] cleaned = new ItemStack[items.length];
        for (int i = 0; i < items.length; i++) {
            ItemStack item = items[i];
            if (item != null && !item.getType().isAir()) {
                cleaned[i] = item.clone();
                hasAny = true;
            }
        }
        if (!hasAny) {
            return "";
        }

        try {
            byte[] raw = ItemStack.serializeItemsAsBytes(cleaned);
            return Base64.getEncoder().encodeToString(raw);
        } catch (UnsupportedOperationException | NoSuchMethodError ex) {
            return serializeViaYamlFallback(cleaned);
        }
    }

    @NotNull
    public static ItemStack[] deserializeFromBase64(@Nullable String base64) {
        if (base64 == null || base64.isBlank()) {
            return new ItemStack[0];
        }
        if (base64.startsWith(YAML_FALLBACK_PREFIX)) {
            return deserializeViaYamlFallback(base64.substring(YAML_FALLBACK_PREFIX.length()));
        }
        byte[] raw = Base64.getDecoder().decode(base64.trim());
        if (raw.length == 0) {
            return new ItemStack[0];
        }
        return ItemStack.deserializeItemsFromBytes(raw);
    }

    /**
     * 提取非空有效物品列表（返回防御性克隆，避免互相污染）。
     */
    @NotNull
    public static List<ItemStack> extractNonEmptyItems(@Nullable ItemStack[] items) {
        if (items == null || items.length == 0) {
            return List.of();
        }
        List<ItemStack> list = new ArrayList<>();
        for (ItemStack item : items) {
            if (item != null && !item.getType().isAir()) {
                list.add(item.clone());
            }
        }
        return list;
    }

    private static String serializeViaYamlFallback(@NotNull ItemStack[] items) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("size", items.length);
        for (int i = 0; i < items.length; i++) {
            if (items[i] != null && !items[i].getType().isAir()) {
                yaml.set("slot." + i, items[i]);
            }
        }
        byte[] utf8 = yaml.saveToString().getBytes(StandardCharsets.UTF_8);
        return YAML_FALLBACK_PREFIX + Base64.getEncoder().encodeToString(utf8);
    }

    private static ItemStack[] deserializeViaYamlFallback(@NotNull String encoded) {
        byte[] utf8 = Base64.getDecoder().decode(encoded.trim());
        String content = new String(utf8, StandardCharsets.UTF_8);
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
        } catch (InvalidConfigurationException ex) {
            throw new IllegalArgumentException("Failed to deserialize fallback YAML kit items", ex);
        }
        int size = Math.max(0, yaml.getInt("size", 0));
        ItemStack[] result = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            result[i] = yaml.getItemStack("slot." + i);
        }
        return result;
    }
}
