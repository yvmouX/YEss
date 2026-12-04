package cn.yvmou.yess.module.nick;

import cn.yvmou.ylib.text.TextRenderer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 昵称格式、长度、字符正则、敏感词黑名单与权限校验器（纯逻辑，无 Bukkit 运行时依赖，便于单测）。
 */
public final class NickValidator {

    /**
     * 仅开放安全视觉样式标签，禁止玩家在昵称中注入 click/hover/selector/nbt 等危险标签。
     */
    private static final MiniMessage SAFE_MINI = MiniMessage.builder()
            .tags(TagResolver.builder()
                    .resolver(StandardTags.color())
                    .resolver(StandardTags.decorations())
                    .resolver(StandardTags.gradient())
                    .resolver(StandardTags.rainbow())
                    .resolver(StandardTags.transition())
                    .resolver(StandardTags.reset())
                    .build())
            .build();

    private static final LegacyComponentSerializer LEGACY_AMP = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    private static final LegacyComponentSerializer LEGACY_SECTION = LegacyComponentSerializer.builder()
            .character(LegacyComponentSerializer.SECTION_CHAR)
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static final Pattern LEGACY_COLOR_PATTERN = Pattern.compile(
            "(?i)[&§]([0-9a-fk-or]|#[0-9a-f]{6}|x([&§][0-9a-f]){6})"
    );
    private static final Pattern MINIMESSAGE_TAG_PATTERN = Pattern.compile("<[^>]+>");

    public enum ErrorCode {
        EMPTY,
        RAW_TOO_LONG,
        NO_COLOR_PERMISSION,
        NO_MINIMESSAGE_PERMISSION,
        TOO_SHORT,
        TOO_LONG,
        INVALID_CHARACTERS,
        BLACKLISTED
    }

    public record ValidationResult(
            boolean valid,
            @Nullable ErrorCode errorCode,
            @Nullable String detail,
            @Nullable Component rendered,
            @Nullable String plainText
    ) {
        public static ValidationResult ok(@NotNull Component rendered, @NotNull String plainText) {
            return new ValidationResult(true, null, null, rendered, plainText);
        }

        public static ValidationResult fail(@NotNull ErrorCode errorCode, @Nullable String detail) {
            return new ValidationResult(false, errorCode, detail, null, null);
        }
    }

    private final int minLength;
    private final int maxLength;
    private final int maxRawLength;
    @Nullable
    private final Pattern allowedPattern;
    private final List<String> blacklistLower;

    public NickValidator(
            int minLength,
            int maxLength,
            int maxRawLength,
            @Nullable String allowedRegex,
            @Nullable List<String> blacklist
    ) {
        this.minLength = Math.max(1, minLength);
        this.maxLength = Math.max(this.minLength, maxLength);
        this.maxRawLength = Math.max(this.maxLength, maxRawLength);
        this.allowedPattern = compileSafePattern(allowedRegex);

        List<String> lower = new ArrayList<>();
        if (blacklist != null) {
            for (String word : blacklist) {
                if (word != null && !word.isBlank()) {
                    lower.add(word.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        this.blacklistLower = Collections.unmodifiableList(lower);
    }

    public int minLength() {
        return minLength;
    }

    public int maxLength() {
        return maxLength;
    }

    public int maxRawLength() {
        return maxRawLength;
    }

    public static boolean containsLegacyColor(@Nullable String raw) {
        return raw != null && LEGACY_COLOR_PATTERN.matcher(raw).find();
    }

    public static boolean containsMiniMessageTag(@Nullable String raw) {
        return raw != null && MINIMESSAGE_TAG_PATTERN.matcher(raw).find();
    }

    @NotNull
    public ValidationResult validate(@Nullable String rawInput, boolean allowColor, boolean allowMiniMessage) {
        if (rawInput == null || rawInput.isBlank()) {
            return ValidationResult.fail(ErrorCode.EMPTY, null);
        }
        String trimmed = rawInput.trim();
        if (trimmed.length() > maxRawLength) {
            return ValidationResult.fail(ErrorCode.RAW_TOO_LONG, String.valueOf(maxRawLength));
        }

        boolean hasLegacy = containsLegacyColor(trimmed);
        boolean hasMini = containsMiniMessageTag(trimmed);

        if (hasLegacy && !allowColor) {
            return ValidationResult.fail(ErrorCode.NO_COLOR_PERMISSION, null);
        }
        if (hasMini && !allowMiniMessage) {
            return ValidationResult.fail(ErrorCode.NO_MINIMESSAGE_PERMISSION, null);
        }

        Component rendered = renderInput(trimmed, allowColor, allowMiniMessage);
        String plain = PLAIN.serialize(rendered).trim();
        if (plain.isEmpty()) {
            return ValidationResult.fail(ErrorCode.EMPTY, null);
        }
        if (plain.length() < minLength) {
            return ValidationResult.fail(ErrorCode.TOO_SHORT, String.valueOf(minLength));
        }
        if (plain.length() > maxLength) {
            return ValidationResult.fail(ErrorCode.TOO_LONG, String.valueOf(maxLength));
        }
        if (allowedPattern != null && !allowedPattern.matcher(plain).matches()) {
            return ValidationResult.fail(ErrorCode.INVALID_CHARACTERS, plain);
        }

        String plainLower = plain.toLowerCase(Locale.ROOT);
        for (String banned : blacklistLower) {
            if (plainLower.contains(banned)) {
                return ValidationResult.fail(ErrorCode.BLACKLISTED, banned);
            }
        }

        return ValidationResult.ok(rendered, plain);
    }

    /**
     * 按权限安全渲染玩家输入的昵称文本。
     */
    @NotNull
    public static Component renderInput(@NotNull String raw, boolean allowColor, boolean allowMiniMessage) {
        Objects.requireNonNull(raw, "raw must not be null");
        if (allowMiniMessage) {
            String normalized = allowColor ? TextRenderer.normalize(raw) : raw;
            try {
                return SAFE_MINI.deserialize(normalized);
            } catch (Exception ignored) {
                return Component.text(raw);
            }
        }
        if (allowColor) {
            String amp = raw.replace('\u00A7', '&');
            return LEGACY_AMP.deserialize(amp);
        }
        return Component.text(raw);
    }

    /**
     * 渲染已通过校验并持久化的昵称（附加可选前缀）。
     */
    @NotNull
    public static Component renderStored(@NotNull String rawNick, @Nullable String prefix) {
        Component body;
        try {
            body = SAFE_MINI.deserialize(TextRenderer.normalize(rawNick));
        } catch (Exception ignored) {
            body = Component.text(rawNick);
        }
        if (prefix == null || prefix.isEmpty()) {
            return body;
        }
        Component prefixComp;
        try {
            prefixComp = SAFE_MINI.deserialize(TextRenderer.normalize(prefix));
        } catch (Exception ignored) {
            prefixComp = Component.text(prefix);
        }
        return prefixComp.append(body);
    }

    /**
     * 将已持久化昵称渲染为传统 {@code §} 字符串（用于 PAPI 占位符输出）。
     */
    @NotNull
    public static String renderStoredLegacy(@NotNull String rawNick, @Nullable String prefix) {
        return LEGACY_SECTION.serialize(renderStored(rawNick, prefix));
    }

    /**
     * 提取已持久化昵称的纯文本内容（用于 {@code /realname} 模糊反查与去重校验）。
     */
    @NotNull
    public static String extractPlain(@NotNull String rawNick) {
        return PLAIN.serialize(renderStored(rawNick, null)).trim();
    }

    @Nullable
    private static Pattern compileSafePattern(@Nullable String regex) {
        if (regex == null || regex.isBlank()) {
            return null;
        }
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException ex) {
            return null;
        }
    }
}
