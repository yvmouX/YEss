package cn.yvmou.yess.module.flight;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Locale;
import java.util.function.Function;

/**
 * CraftEngine 自定义物品识别软挂钩（零硬编译依赖，纯反射封装
 * {@code net.momirealms.craftengine.bukkit.api.CraftEngineItems#getCustomItemId(ItemStack)}）。
 */
public final class CraftEngineItemHook {

    public static final String CLASS_CRAFT_ENGINE_ITEMS = "net.momirealms.craftengine.bukkit.api.CraftEngineItems";
    public static final String CLASS_KEY = "net.momirealms.craftengine.core.util.Key";

    private volatile Handles handles;
    private volatile boolean resolutionAttempted;
    private volatile Function<ItemStack, String> overrideResolver;

    public void setOverrideResolver(@Nullable Function<ItemStack, String> resolver) {
        this.overrideResolver = resolver;
    }

    public boolean isAvailable() {
        if (overrideResolver != null) {
            return true;
        }
        return isPluginInstalled() && resolveHandles() != null;
    }

    /**
     * 解析物品的 CraftEngine 自定义物品 ID（规范小写 {@code namespace:id}）；
     * 非 CraftEngine 物品或插件未安装时返回 {@code null}。
     */
    @Nullable
    public String getCustomItemId(@Nullable ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return null;
        }
        Function<ItemStack, String> override = this.overrideResolver;
        if (override != null) {
            try {
                String raw = override.apply(item);
                return (raw == null || raw.isBlank()) ? null : raw.trim().toLowerCase(Locale.ROOT);
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (!isPluginInstalled()) {
            return null;
        }
        Handles h = resolveHandles();
        if (h == null) {
            return null;
        }
        try {
            Object key = h.getCustomItemId.invoke(null, item);
            if (key == null) {
                return null;
            }
            Object raw = h.keyAsString != null ? h.keyAsString.invoke(key) : key.toString();
            if (raw instanceof String s && !s.isBlank()) {
                return s.trim().toLowerCase(Locale.ROOT);
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isPluginInstalled() {
        try {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Plugin plugin = Bukkit.getPluginManager().getPlugin("CraftEngine");
            return plugin != null && plugin.isEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    private Handles resolveHandles() {
        Handles cached = this.handles;
        if (cached != null) {
            return cached;
        }
        if (resolutionAttempted) {
            return null;
        }
        synchronized (this) {
            if (this.handles != null) {
                return this.handles;
            }
            if (this.resolutionAttempted) {
                return null;
            }
            this.resolutionAttempted = true;
            try {
                ClassLoader cl = resolveCraftEngineClassLoader();
                Handles resolved = new Handles(cl);
                this.handles = resolved;
                return resolved;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static ClassLoader resolveCraftEngineClassLoader() {
        try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("CraftEngine");
            if (plugin != null) {
                return plugin.getClass().getClassLoader();
            }
        } catch (Throwable ignored) {
        }
        return CraftEngineItemHook.class.getClassLoader();
    }

    private static final class Handles {
        final Method getCustomItemId;
        final Method keyAsString;

        Handles(@NotNull ClassLoader cl) throws Exception {
            Class<?> itemsClass = Class.forName(CLASS_CRAFT_ENGINE_ITEMS, true, cl);
            this.getCustomItemId = itemsClass.getMethod("getCustomItemId", ItemStack.class);
            Method asString = null;
            try {
                Class<?> keyClass = Class.forName(CLASS_KEY, true, cl);
                asString = keyClass.getMethod("asString");
            } catch (Throwable ignored) {
            }
            this.keyAsString = asString;
        }
    }
}
