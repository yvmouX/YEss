package cn.yvmou.yess.module.signext;

import cn.yvmou.ylib.text.TextRenderer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 木牌内容解析与富文本渲染工具（纯逻辑，便于单元测试）。
 */
public final class SignParser {

    public static final String CONSOLE_PREFIX = "console:";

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

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private SignParser() {
    }

    /**
     * 解析后的功能木牌动作描述。
     *
     * @param type           功能木牌类型
     * @param argument       第 2 行主参数（地标名/礼包名/子服名）或拼接后的完整命令文本
     * @param consoleCommand 仅对 {@link SignActionType#COMMAND} 生效：是否以控制台身份执行
     */
    public record ParsedSign(
            @NotNull SignActionType type,
            @NotNull String argument,
            boolean consoleCommand
    ) {
    }

    /**
     * 从木牌的 4 行纯文本中识别功能木牌类型及参数。
     */
    @NotNull
    public static Optional<ParsedSign> parsePlainLines(@NotNull List<String> plainLines) {
        if (plainLines.isEmpty()) {
            return Optional.empty();
        }
        // 首行去除格式代码后再识别标签，防止玩家通过颜色码绕过创建权限校验
        String rawLine0 = plainLines.get(0);
        String strippedLine0 = stripAnyFormatting(rawLine0);
        Optional<SignActionType> optType = SignActionType.fromPlainHeader(strippedLine0);
        if (optType.isEmpty()) {
            return Optional.empty();
        }
        SignActionType type = optType.get();
        String line1 = plainLines.size() > 1 && plainLines.get(1) != null ? plainLines.get(1).trim() : "";

        if (type == SignActionType.COMMAND) {
            StringBuilder sb = new StringBuilder();
            for (int i = 1; i < Math.min(4, plainLines.size()); i++) {
                String part = plainLines.get(i);
                if (part != null && !part.isBlank()) {
                    if (!sb.isEmpty()) {
                        sb.append(' ');
                    }
                    sb.append(part.trim());
                }
            }
            String full = sb.toString().trim();
            boolean console = false;
            if (full.toLowerCase(Locale.ROOT).startsWith(CONSOLE_PREFIX)) {
                console = true;
                full = full.substring(CONSOLE_PREFIX.length()).trim();
            }
            if (full.startsWith("/")) {
                full = full.substring(1).trim();
            }
            return Optional.of(new ParsedSign(type, full, console));
        }

        return Optional.of(new ParsedSign(type, stripAnyFormatting(line1), false));
    }

    /**
     * 从 Adventure Component 列表直接解析功能木牌。
     */
    @NotNull
    public static Optional<ParsedSign> parseComponentLines(@NotNull List<Component> lines) {
        List<String> plain = lines.stream()
                .map(c -> c == null ? "" : PLAIN.serialize(c))
                .toList();
        return parsePlainLines(plain);
    }

    /**
     * 校验功能木牌参数是否完整合法。
     */
    public static boolean hasValidArguments(@NotNull ParsedSign parsed) {
        return switch (parsed.type()) {
            case WARP, KIT, COMMAND, SERVER -> !parsed.argument().isBlank();
            case SPAWN, HEAL, FEED, TRASH -> true;
        };
    }

    /**
     * 替换 {@code [Command]} 木牌命令中的玩家占位符。
     */
    @NotNull
    public static String applyCommandPlaceholders(@NotNull String commandTemplate, @NotNull String playerName, @NotNull String playerUuid) {
        return commandTemplate
                .replace("%player%", playerName)
                .replace("%uuid%", playerUuid);
    }

    /**
     * 按权限渲染普通木牌行（同时隔离传统 {@code &} 颜色码与 MiniMessage 标签）。
     */
    @NotNull
    public static Component renderSignLine(@Nullable String raw, boolean allowLegacyColor, boolean allowMiniMessage) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        if (allowMiniMessage) {
            String normalized = allowLegacyColor ? TextRenderer.normalize(raw) : raw;
            try {
                return SAFE_MINI.deserialize(normalized);
            } catch (Exception ignored) {
                return Component.text(raw);
            }
        }
        if (allowLegacyColor) {
            return LEGACY_AMP.deserialize(raw.replace('\u00A7', '&'));
        }
        return Component.text(raw);
    }

    /**
     * 去除可能存在的传统颜色码与 MiniMessage 标签，得到干净纯文本用于标签匹配。
     */
    @NotNull
    public static String stripAnyFormatting(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        try {
            Component comp = SAFE_MINI.deserialize(TextRenderer.normalize(raw));
            return PLAIN.serialize(comp).trim();
        } catch (Exception ignored) {
            return raw.trim();
        }
    }
}
