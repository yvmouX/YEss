package cn.yvmou.yess.core;

import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 统一音效解析与安全播放工具（支持现代点分资源键、自定义命名空间键及旧式大写下划线枚举名）。
 * <p>
 * 遵循 Paper / Folia / Canvas 线程模型：调用 {@link #play(Player, CoreConfig.SoundSpec)} 时
 * 必须位于目标玩家所属的实体线程中。
 * </p>
 */
public final class SoundEffects {

    private SoundEffects() {
    }

    /**
     * 将配置中的音效名称解析为 Bukkit {@link Sound}（优先匹配点分资源键如 {@code block.note_block.banjo}，
     * 并兼容旧式大写下划线枚举名如 {@code BLOCK_NOTE_BLOCK_BANJO}）。
     */
    @Nullable
    public static Sound resolveBukkitSound(@Nullable String soundName) {
        if (soundName == null || soundName.isBlank()) {
            return null;
        }
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
        } catch (Throwable ignored) {
            return null;
        }
        String trimmed = soundName.trim().toLowerCase(Locale.ROOT);
        NamespacedKey directKey = NamespacedKey.fromString(trimmed);
        if (directKey != null) {
            try {
                Sound exact = Registry.SOUNDS.get(directKey);
                if (exact != null) {
                    return exact;
                }
            } catch (Throwable ignored) {
            }
        }
        // 兼容旧式枚举风格名称（如 BLOCK_NOTE_BLOCK_BANJO -> block.note_block.banjo）
        String withoutNs = trimmed.startsWith("minecraft:") ? trimmed.substring("minecraft:".length()) : trimmed;
        if (withoutNs.indexOf('.') < 0 && withoutNs.indexOf('_') >= 0) {
            try {
                for (Sound candidate : Registry.SOUNDS) {
                    Key key = keyOfSound(candidate);
                    if (key != null && key.value().replace('.', '_').equals(withoutNs)) {
                        return candidate;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 将配置中的音效名称规范解析为 Adventure {@link Key}（支持原版点分键、自定义命名空间键与旧枚举名回退）。
     */
    @Nullable
    public static Key resolveSoundKey(@Nullable String soundName) {
        if (soundName == null || soundName.isBlank()) {
            return null;
        }
        Sound bukkitSound = resolveBukkitSound(soundName);
        if (bukkitSound != null) {
            return keyOfSound(bukkitSound);
        }
        String trimmed = soundName.trim().toLowerCase(Locale.ROOT);
        // 仅当包含 '.' 或 ':' 时作为自定义/点分资源键直接解析，避免未知的纯下划线旧枚举名被误判为有效键
        if (trimmed.indexOf('.') >= 0 || trimmed.indexOf(':') >= 0) {
            NamespacedKey parsed = NamespacedKey.fromString(trimmed);
            if (parsed != null) {
                return Key.key(parsed.getNamespace(), parsed.getKey());
            }
        }
        return null;
    }

    /**
     * 在当前实体线程安全播放指定 {@link CoreConfig.SoundSpec}。
     *
     * @return 若成功触发播放返回 {@code true}，静音、离线或解析失败返回 {@code false}
     */
    public static boolean play(@NotNull Player player, @Nullable CoreConfig.SoundSpec spec) {
        if (spec == null || !spec.isPlayable()) {
            return false;
        }
        return play(player, spec.sound(), spec.volume(), spec.pitch());
    }

    /**
     * 在当前实体线程安全播放指定音效。
     *
     * @return 若成功触发播放返回 {@code true}，静音、离线或解析失败返回 {@code false}
     */
    public static boolean play(@NotNull Player player, @Nullable String soundName, float volume, float pitch) {
        if (soundName == null || soundName.isBlank() || volume <= 0.0f || !player.isOnline()) {
            return false;
        }
        float safePitch = Math.max(0.1f, Math.min(2.0f, pitch));
        try {
            Sound bukkitSound = resolveBukkitSound(soundName);
            if (bukkitSound != null) {
                player.playSound(player.getLocation(), bukkitSound, volume, safePitch);
                return true;
            }
            Key key = resolveSoundKey(soundName);
            if (key != null) {
                player.playSound(net.kyori.adventure.sound.Sound.sound(
                        key,
                        net.kyori.adventure.sound.Sound.Source.MASTER,
                        volume,
                        safePitch
                ));
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Nullable
    @SuppressWarnings("removal")
    private static Key keyOfSound(@NotNull Sound sound) {
        try {
            NamespacedKey nsKey = Registry.SOUNDS.getKey(sound);
            if (nsKey != null) {
                return Key.key(nsKey.getNamespace(), nsKey.getKey());
            }
        } catch (RuntimeException ignored) {
            // MockBukkit 未实现 Registry#getKey（抛出 TestAbortedException 子类），回退至 Sound#key()
        }
        return sound.key();
    }
}
