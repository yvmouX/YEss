package cn.yvmou.yess.module.chat;

import cn.yvmou.ylib.text.TextRenderer;
import cn.yvmou.yess.papi.PlaceholderRegistry;
import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 聊天消息格式化与防注入工具。
 * <ul>
 *     <li>严格隔离模板与玩家输入：玩家文本通过 Adventure {@link Placeholder#component} 嵌入，绝不二次解析为 MiniMessage 或 PAPI。</li>
 *     <li>权限分级：无权限 → 纯文本；{@code yess.chat.color} → 仅解析 {@code &}/{@code &#RRGGBB}（绝不解析 {@code <tag>}）；{@code yess.chat.minimessage} → 仅允许安全样式标签（颜色/渐变/装饰），禁止 {@code <click>} 等危险标签注入。</li>
 *     <li>支持 {@code @玩家名} 高亮替换与跨服被提及目标收集。</li>
 * </ul>
 */
public final class ChatFormatter {

    private static final MiniMessage FULL_MINI = MiniMessage.miniMessage();

    private static final MiniMessage SAFE_PLAYER_MINI = MiniMessage.builder()
            .tags(TagResolver.builder()
                    .resolver(StandardTags.color())
                    .resolver(StandardTags.decorations())
                    .resolver(StandardTags.gradient())
                    .resolver(StandardTags.rainbow())
                    .resolver(StandardTags.reset())
                    .build())
            .build();

    private static final LegacyComponentSerializer AMPERSAND_LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    private static final Pattern YESS_PLACEHOLDER_PATTERN = Pattern.compile("%yess_([a-zA-Z0-9_]+)%");

    public record MentionCandidate(@NotNull UUID uuid, @NotNull String name, @NotNull String server) {
    }

    public record MentionResult(
            @NotNull Component component,
            @NotNull List<MentionCandidate> mentioned
    ) {
    }

    private ChatFormatter() {
    }

    /**
     * 按发送者权限安全格式化玩家输入的聊天内容。
     */
    @NotNull
    public static Component formatPlayerMessage(
            @NotNull String rawText,
            boolean allowColor,
            boolean allowMiniMessage
    ) {
        if (rawText.isEmpty()) {
            return Component.empty();
        }
        if (allowMiniMessage) {
            String normalized = allowColor ? TextRenderer.normalize(rawText) : rawText;
            try {
                return SAFE_PLAYER_MINI.deserialize(normalized);
            } catch (Exception ignored) {
                return Component.text(rawText);
            }
        }
        if (allowColor) {
            // 使用 LegacyComponentSerializer 仅解析 & / &#RRGGBB，所有 <tag> 一律作为纯文本保留，彻底防 MiniMessage 注入
            return AMPERSAND_LEGACY.deserialize(rawText);
        }
        return Component.text(rawText);
    }

    /**
     * 检测并高亮消息中的 {@code @玩家名}（支持跨服在线玩家列表）。
     */
    @NotNull
    public static MentionResult applyMentions(
            @NotNull Component messageComponent,
            @NotNull String plainText,
            @NotNull Collection<MentionCandidate> candidates,
            @Nullable UUID senderUuid,
            @NotNull ChatConfig.MentionSettings settings
    ) {
        if (!settings.enabled() || plainText.isEmpty() || candidates.isEmpty()) {
            return new MentionResult(messageComponent, List.of());
        }
        String prefix = settings.prefix();
        if (!plainText.contains(prefix)) {
            return new MentionResult(messageComponent, List.of());
        }

        // 按名称长度降序匹配，避免 @Alex 抢先截断 @Alex123
        List<MentionCandidate> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator.comparingInt((MentionCandidate c) -> c.name().length()).reversed());

        Set<UUID> seen = new LinkedHashSet<>();
        List<MentionCandidate> matched = new ArrayList<>();
        Component current = messageComponent;

        for (MentionCandidate candidate : sorted) {
            if (!settings.allowSelf() && senderUuid != null && senderUuid.equals(candidate.uuid())) {
                continue;
            }
            if (candidate.name().isBlank()) {
                continue;
            }
            Pattern mentionPattern = Pattern.compile(
                    Pattern.quote(prefix + candidate.name()) + "(?![A-Za-z0-9_])",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
            );
            if (!mentionPattern.matcher(plainText).find()) {
                continue;
            }
            if (seen.add(candidate.uuid())) {
                matched.add(candidate);
            }
            Component highlight = renderMentionTag(settings.format(), candidate.name());
            TextReplacementConfig replacement = TextReplacementConfig.builder()
                    .match(mentionPattern)
                    .replacement(highlight)
                    .build();
            current = current.replaceText(replacement);
        }

        return new MentionResult(current, List.copyOf(matched));
    }

    @NotNull
    public static Component renderMentionTag(@NotNull String formatTemplate, @NotNull String targetName) {
        String safeTpl = TextRenderer.normalize(formatTemplate).replace("{name}", "<yess_mention_name>");
        try {
            return FULL_MINI.deserialize(safeTpl, Placeholder.component("yess_mention_name", Component.text(targetName)));
        } catch (Exception ignored) {
            return Component.text("@" + targetName);
        }
    }

    /**
     * 渲染聊天格式模板（支持 PAPI 与安全 Component 插值）。
     */
    @NotNull
    public static Component renderChatTemplate(
            @NotNull String template,
            @Nullable Player player,
            @Nullable PlaceholderRegistry yessPlaceholders,
            @NotNull String serverId,
            @NotNull String serverDisplay,
            @NotNull String playerName,
            @NotNull Component displayName,
            @NotNull String worldName,
            @NotNull Component messageComponent
    ) {
        String resolvedTemplate = applyPlaceholdersToTemplate(template, player, yessPlaceholders);
        String normalized = TextRenderer.normalize(resolvedTemplate)
                .replace("{server}", "<yess_c_server>")
                .replace("{server_display}", "<yess_c_server_display>")
                .replace("{player}", "<yess_c_player>")
                .replace("{displayname}", "<yess_c_displayname>")
                .replace("{world}", "<yess_c_world>")
                .replace("{message}", "<yess_c_message>");

        Component serverDisplayComp = parseMiniSafe(serverDisplay);
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("yess_c_server", Component.text(serverId)))
                .resolver(Placeholder.component("yess_c_server_display", serverDisplayComp))
                .resolver(Placeholder.component("yess_c_player", Component.text(playerName)))
                .resolver(Placeholder.component("yess_c_displayname", displayName))
                .resolver(Placeholder.component("yess_c_world", Component.text(worldName)))
                .resolver(Placeholder.component("yess_c_message", messageComponent))
                .build();

        try {
            return FULL_MINI.deserialize(normalized, resolver);
        } catch (Exception ignored) {
            return Component.text(playerName + ": ").append(messageComponent);
        }
    }

    /**
     * 渲染跨服广播接收到的聊天组件。
     */
    @NotNull
    public static Component renderCrossServerTemplate(
            @NotNull String template,
            @NotNull String sourceServer,
            @NotNull String serverDisplay,
            @NotNull String senderName,
            @NotNull Component renderedComponent,
            @NotNull Component messageComponent
    ) {
        String normalized = TextRenderer.normalize(template)
                .replace("{server}", "<yess_x_server>")
                .replace("{server_display}", "<yess_x_server_display>")
                .replace("{player}", "<yess_x_player>")
                .replace("{rendered}", "<yess_x_rendered>")
                .replace("{message}", "<yess_x_message>");

        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("yess_x_server", Component.text(sourceServer)))
                .resolver(Placeholder.component("yess_x_server_display", parseMiniSafe(serverDisplay)))
                .resolver(Placeholder.component("yess_x_player", Component.text(senderName)))
                .resolver(Placeholder.component("yess_x_rendered", renderedComponent))
                .resolver(Placeholder.component("yess_x_message", messageComponent))
                .build();

        try {
            return FULL_MINI.deserialize(normalized, resolver);
        } catch (Exception ignored) {
            return renderedComponent;
        }
    }

    /**
     * 对配置模板解析 PlaceholderAPI 变量（永不作用于玩家正文），并在未安装 PAPI 时自动回退解析内部 {@code %yess_*%} 变量。
     */
    @NotNull
    public static String applyPlaceholdersToTemplate(
            @NotNull String template,
            @Nullable Player player,
            @Nullable PlaceholderRegistry yessPlaceholders
    ) {
        Objects.requireNonNull(template, "template");
        if (template.indexOf('%') < 0) {
            return template;
        }
        String result = template;
        if (player != null && isPlaceholderApiAvailable()) {
            try {
                result = PlaceholderApiHook.setPlaceholders(player, result);
            } catch (Throwable ignored) {
            }
        }
        if (yessPlaceholders != null && result.contains("%yess_")) {
            Matcher matcher = YESS_PLACEHOLDER_PATTERN.matcher(result);
            StringBuilder sb = new StringBuilder(result.length());
            int lastEnd = 0;
            while (matcher.find()) {
                sb.append(result, lastEnd, matcher.start());
                String key = matcher.group(1);
                String val = yessPlaceholders.resolve(player, key);
                sb.append(val != null ? val : matcher.group(0));
                lastEnd = matcher.end();
            }
            sb.append(result, lastEnd, result.length());
            result = sb.toString();
        }
        return result;
    }

    @NotNull
    private static Component parseMiniSafe(@NotNull String raw) {
        if (raw.isEmpty()) {
            return Component.empty();
        }
        try {
            return FULL_MINI.deserialize(TextRenderer.normalize(raw));
        } catch (Exception ignored) {
            return Component.text(raw);
        }
    }

    private static boolean isPlaceholderApiAvailable() {
        try {
            return Bukkit.getServer() != null
                    && Bukkit.getPluginManager() != null
                    && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 惰性加载占位符桥接类，避免未安装 PlaceholderAPI 时触发 {@link NoClassDefFoundError}。
     */
    private static final class PlaceholderApiHook {
        private static String setPlaceholders(Player player, String text) {
            return PlaceholderAPI.setPlaceholders(player, text);
        }
    }
}
