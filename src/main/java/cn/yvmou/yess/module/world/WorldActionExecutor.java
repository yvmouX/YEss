package cn.yvmou.yess.module.world;

import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.SoundEffects;
import cn.yvmou.yess.module.chat.ChatFormatter;
import cn.yvmou.yess.papi.PlaceholderRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 世界进出动作链解析与 Paper/Folia/Canvas 线程安全执行器。
 * <p>
 * 支持以下动作语法（前缀不区分大小写，支持独立 {@code [delay:<ticks>]} 或行内前缀延迟）：
 * <ul>
 *     <li>{@code [delay:<ticks>]} — 为后续动作累加延迟 tick</li>
 *     <li>{@code [console] <cmd>} — 全局线程以控制台身份执行命令</li>
 *     <li>{@code [player] <cmd>} — 玩家实体线程以玩家身份执行命令</li>
 *     <li>{@code [message] <MiniMessage>} — 玩家实体线程发送富文本消息（空内容静默跳过）</li>
 *     <li>{@code [actionbar] <MiniMessage>} — 玩家实体线程发送动作栏文本（空内容静默跳过）</li>
 *     <li>{@code [title] <title>|<subtitle>|<fadeIn>|<stay>|<fadeOut>} — 玩家实体线程发送标题（后三项可选，默认 10/40/10 tick）</li>
 *     <li>{@code [sound] <sound_key> [volume] [pitch]} — 玩家实体线程播放音效（复用 {@link SoundEffects}）</li>
 * </ul>
 * 统一替换变量：{@code %player%}、{@code %uuid%}、{@code %world%}、{@code %world_alias%}、{@code %server%}、{@code %from_world%}，
 * 并自动展开 PlaceholderAPI 与内部 {@code %yess_*%} 占位符。
 * </p>
 */
public final class WorldActionExecutor {

    private static final Pattern INLINE_DELAY_PATTERN = Pattern.compile("^\\[delay\\s*:\\s*(\\d+)]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern STANDALONE_DELAY_SPACE_PATTERN = Pattern.compile("^\\[delay]\\s+(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION_TAG_PATTERN = Pattern.compile("^\\[([a-zA-Z_]+)]\\s*(.*)$");

    public enum ActionType {
        DELAY,
        CONSOLE,
        PLAYER,
        MESSAGE,
        ACTIONBAR,
        TITLE,
        SOUND
    }

    public record ActionContext(
            @NotNull String playerName,
            @NotNull UUID playerUuid,
            @NotNull String worldName,
            @NotNull String worldAlias,
            @NotNull String serverId,
            @NotNull String fromWorldName
    ) {
        public ActionContext {
            Objects.requireNonNull(playerName, "playerName");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(worldName, "worldName");
            worldAlias = (worldAlias == null || worldAlias.isBlank()) ? worldName : worldAlias;
            serverId = serverId == null ? "" : serverId;
            fromWorldName = fromWorldName == null ? "" : fromWorldName;
        }
    }

    public record ParsedTitle(
            @NotNull String title,
            @NotNull String subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks
    ) {
    }

    public record ParsedSound(
            @NotNull String soundKey,
            float volume,
            float pitch
    ) {
    }

    public record ParsedAction(
            @NotNull ActionType type,
            @NotNull String body,
            long inlineDelayTicks
    ) {
    }

    private WorldActionExecutor() {
    }

    /**
     * 解析单行动作指令。返回 {@code null} 表示空行或无法识别的动作语法。
     */
    @Nullable
    public static ParsedAction parseLine(@Nullable String rawLine) {
        if (rawLine == null) {
            return null;
        }
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty()) {
            return null;
        }

        long inlineDelay = 0L;
        Matcher delayColon = INLINE_DELAY_PATTERN.matcher(trimmed);
        if (delayColon.matches()) {
            long ticks = parseNonNegativeLong(delayColon.group(1), 0L);
            String remainder = delayColon.group(2).trim();
            if (remainder.isEmpty()) {
                return new ParsedAction(ActionType.DELAY, "", ticks);
            }
            inlineDelay = ticks;
            trimmed = remainder;
        } else {
            Matcher delaySpace = STANDALONE_DELAY_SPACE_PATTERN.matcher(trimmed);
            if (delaySpace.matches()) {
                long ticks = parseNonNegativeLong(delaySpace.group(1), 0L);
                return new ParsedAction(ActionType.DELAY, "", ticks);
            }
        }

        Matcher tagMatcher = ACTION_TAG_PATTERN.matcher(trimmed);
        if (!tagMatcher.matches()) {
            return null;
        }
        String tag = tagMatcher.group(1).toLowerCase(Locale.ROOT);
        String body = tagMatcher.group(2) == null ? "" : tagMatcher.group(2).trim();

        ActionType type = switch (tag) {
            case "console", "cmd", "command" -> ActionType.CONSOLE;
            case "player" -> ActionType.PLAYER;
            case "message", "msg" -> ActionType.MESSAGE;
            case "actionbar", "ab" -> ActionType.ACTIONBAR;
            case "title" -> ActionType.TITLE;
            case "sound" -> ActionType.SOUND;
            default -> null;
        };
        if (type == null) {
            return null;
        }
        return new ParsedAction(type, body, inlineDelay);
    }

    /**
     * 解析 {@code [title] <title>|<subtitle>|<fadeIn>|<stay>|<fadeOut>}。
     */
    @NotNull
    public static ParsedTitle parseTitleBody(@NotNull String body) {
        String[] parts = body.split("\\|", -1);
        String title = parts.length > 0 ? parts[0].trim() : "";
        String subtitle = parts.length > 1 ? parts[1].trim() : "";
        int fadeIn = parts.length > 2 ? parseNonNegativeInt(parts[2], 10) : 10;
        int stay = parts.length > 3 ? parseNonNegativeInt(parts[3], 40) : 40;
        int fadeOut = parts.length > 4 ? parseNonNegativeInt(parts[4], 10) : 10;
        return new ParsedTitle(title, subtitle, fadeIn, stay, fadeOut);
    }

    /**
     * 解析 {@code [sound] <sound_key> [volume] [pitch]}。
     */
    @Nullable
    public static ParsedSound parseSoundBody(@NotNull String body) {
        String trimmed = body.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] tokens = trimmed.split("\\s+");
        String key = tokens[0].trim();
        if (key.isEmpty()) {
            return null;
        }
        float volume = tokens.length > 1 ? parseFloat(tokens[1], 1.0f) : 1.0f;
        float pitch = tokens.length > 2 ? parseFloat(tokens[2], 1.0f) : 1.0f;
        return new ParsedSound(key, Math.max(0.0f, volume), Math.max(0.1f, Math.min(2.0f, pitch)));
    }

    /**
     * 展开全部内置变量（{@code %player%} 等）与 PlaceholderAPI / {@code %yess_*%} 占位符。
     */
    @NotNull
    public static String applyVariables(
            @NotNull String raw,
            @NotNull ActionContext ctx,
            @Nullable Player player,
            @Nullable PlaceholderRegistry placeholders
    ) {
        if (raw.isEmpty()) {
            return "";
        }
        String text = raw
                .replace("%player%", ctx.playerName())
                .replace("%uuid%", ctx.playerUuid().toString())
                .replace("%world%", ctx.worldName())
                .replace("%world_alias%", ctx.worldAlias())
                .replace("%server%", ctx.serverId())
                .replace("%from_world%", ctx.fromWorldName());
        if (text.indexOf('%') >= 0) {
            text = ChatFormatter.applyPlaceholdersToTemplate(text, player, placeholders);
        }
        return text;
    }

    /**
     * 按声明顺序线程安全地执行世界动作链（默认假设调用方未必处于玩家实体线程）。
     */
    public static void executeChain(
            @NotNull ModuleContext moduleContext,
            @NotNull Player player,
            @NotNull List<String> rawLines,
            @NotNull ActionContext ctx,
            @Nullable PlaceholderRegistry placeholders
    ) {
        executeChain(moduleContext, player, rawLines, ctx, placeholders, false);
    }

    /**
     * 按声明顺序线程安全地执行世界动作链。
     *
     * @param onPlayerEntityThread 调用方当前是否已位于目标玩家实体线程（如 {@code PlayerQuitEvent} / {@code PlayerChangedWorldEvent}）
     */
    public static void executeChain(
            @NotNull ModuleContext moduleContext,
            @NotNull Player player,
            @NotNull List<String> rawLines,
            @NotNull ActionContext ctx,
            @Nullable PlaceholderRegistry placeholders,
            boolean onPlayerEntityThread
    ) {
        if (rawLines.isEmpty()) {
            return;
        }
        long cumulativeDelay = 0L;
        for (String line : rawLines) {
            ParsedAction parsed = parseLine(line);
            if (parsed == null) {
                continue;
            }
            if (parsed.type() == ActionType.DELAY) {
                cumulativeDelay += parsed.inlineDelayTicks();
                continue;
            }
            long totalDelay = cumulativeDelay + parsed.inlineDelayTicks();
            dispatchSingleAction(moduleContext, player, parsed, ctx, placeholders, totalDelay, onPlayerEntityThread);
        }
    }

    private static void dispatchSingleAction(
            @NotNull ModuleContext mc,
            @NotNull Player player,
            @NotNull ParsedAction action,
            @NotNull ActionContext ctx,
            @Nullable PlaceholderRegistry placeholders,
            long delayTicks,
            boolean onPlayerEntityThread
    ) {
        if (action.type() == ActionType.CONSOLE) {
            // 严格遵守 Folia/Canvas 线程模型：
            // 1. 变量与 PAPI 必须在玩家实体线程安全展开，绝不在全局线程跨区域读取玩家状态；
            // 2. 延迟动作在玩家实体线程计时，玩家离线即中止执行；
            // 3. 展开后的纯命令字符串再投递至全局线程执行 Bukkit.dispatchCommand。
            if (delayTicks == 0L && onPlayerEntityThread) {
                String resolved = applyVariables(action.body(), ctx, player, placeholders);
                String cmd = sanitizeCommand(resolved);
                if (!cmd.isEmpty()) {
                    mc.runTask(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                }
                return;
            }
            Runnable resolveAndDispatch = () -> {
                if (!player.isOnline()) {
                    return;
                }
                String resolved = applyVariables(action.body(), ctx, player, placeholders);
                String cmd = sanitizeCommand(resolved);
                if (!cmd.isEmpty()) {
                    mc.runTask(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                }
            };
            if (delayTicks > 0L) {
                mc.runLater(player, resolveAndDispatch, delayTicks);
            } else {
                mc.runTask(player, resolveAndDispatch);
            }
            return;
        }

        // 其余动作（player/message/actionbar/title/sound）均在玩家实体线程执行
        Runnable entityTask = () -> {
            if (!player.isOnline()) {
                return;
            }
            String resolved = applyVariables(action.body(), ctx, player, placeholders);
            switch (action.type()) {
                case PLAYER -> {
                    String cmd = sanitizeCommand(resolved);
                    if (!cmd.isEmpty()) {
                        player.performCommand(cmd);
                    }
                }
                case MESSAGE -> {
                    if (!resolved.isBlank()) {
                        player.sendMessage(ComponentFormatter.format(resolved));
                    }
                }
                case ACTIONBAR -> {
                    if (!resolved.isBlank()) {
                        player.sendActionBar(ComponentFormatter.format(resolved));
                    }
                }
                case TITLE -> {
                    ParsedTitle spec = parseTitleBody(resolved);
                    if (spec.title().isBlank() && spec.subtitle().isBlank()) {
                        return;
                    }
                    Component mainTitle = spec.title().isBlank() ? Component.empty() : ComponentFormatter.format(spec.title());
                    Component subTitle = spec.subtitle().isBlank() ? Component.empty() : ComponentFormatter.format(spec.subtitle());
                    Title.Times times = Title.Times.times(
                            Duration.ofMillis(spec.fadeInTicks() * 50L),
                            Duration.ofMillis(spec.stayTicks() * 50L),
                            Duration.ofMillis(spec.fadeOutTicks() * 50L)
                    );
                    player.showTitle(Title.title(mainTitle, subTitle, times));
                }
                case SOUND -> {
                    ParsedSound sound = parseSoundBody(resolved);
                    if (sound != null && sound.volume() > 0.0f) {
                        SoundEffects.play(player, sound.soundKey(), sound.volume(), sound.pitch());
                    }
                }
                default -> {
                }
            }
        };

        if (delayTicks > 0L) {
            mc.runLater(player, entityTask, delayTicks);
        } else if (onPlayerEntityThread) {
            entityTask.run();
        } else {
            mc.runTask(player, entityTask);
        }
    }

    @NotNull
    private static String sanitizeCommand(@NotNull String raw) {
        String s = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (s.startsWith("/")) {
            s = s.substring(1).trim();
        }
        return s;
    }

    private static long parseNonNegativeLong(@Nullable String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static int parseNonNegativeInt(@Nullable String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static float parseFloat(@Nullable String raw, float fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Float.parseFloat(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
