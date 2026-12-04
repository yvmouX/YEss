package cn.yvmou.yess.core;

import cn.yvmou.ylib.text.TextRenderer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 安全的 MiniMessage + 传统颜色码（{@code &}/{@code §}/Hex）模板渲染器。
 * <p>
 * 支持 {@code {0}}、{@code {1}} 位置占位符：
 * <ul>
 *     <li>位于普通文本中的占位符通过 {@link TagResolver} 安全嵌入，防止玩家输入注入 MiniMessage 标签，同时支持直接传入 {@link Component}。</li>
 *     <li>位于标签属性内的占位符（如 {@code <click:run_command:'/tpaccept {0}'>}）自动进行属性字符转义。</li>
 * </ul>
 * </p>
 */
public final class ComponentFormatter {

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private ComponentFormatter() {
    }

    @NotNull
    public static Component format(@Nullable String template, @NotNull Object... args) {
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        String normalized = TextRenderer.normalize(template);
        if (args.length == 0) {
            return parseSafe(normalized, TagResolver.empty());
        }

        List<TagResolver> resolvers = new ArrayList<>(args.length);
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            Component comp = (arg instanceof Component c)
                    ? c
                    : Component.text(arg == null ? "" : String.valueOf(arg));
            resolvers.add(Placeholder.component("yess_arg_" + i, comp));
        }

        StringBuilder out = new StringBuilder(normalized.length() + 32);
        boolean inTag = false;
        int len = normalized.length();
        int i = 0;
        while (i < len) {
            char ch = normalized.charAt(i);
            if (ch == '<' && (i == 0 || normalized.charAt(i - 1) != '\\')) {
                inTag = true;
                out.append(ch);
                i++;
                continue;
            }
            if (ch == '>' && inTag) {
                inTag = false;
                out.append(ch);
                i++;
                continue;
            }
            if (ch == '{') {
                int close = normalized.indexOf('}', i + 1);
                if (close > i + 1 && close - i <= 5) {
                    int idx = parseNonNegativeInt(normalized, i + 1, close);
                    if (idx >= 0) {
                        if (idx < args.length) {
                            if (inTag) {
                                out.append(escapeTagAttribute(plainString(args[idx])));
                            } else {
                                out.append("<yess_arg_").append(idx).append('>');
                            }
                        }
                        i = close + 1;
                        continue;
                    }
                }
            }
            out.append(ch);
            i++;
        }

        return parseSafe(out.toString(), TagResolver.resolver(resolvers));
    }

    @NotNull
    public static String replacePlain(@Nullable String template, @NotNull Object... args) {
        if (template == null || template.isEmpty()) {
            return "";
        }
        String result = template;
        for (int i = 0; i < args.length; i++) {
            result = result.replace("{" + i + "}", plainString(args[i]));
        }
        return result;
    }

    private static Component parseSafe(String miniText, TagResolver resolver) {
        try {
            return MINI.deserialize(miniText, resolver);
        } catch (Exception ignored) {
            return Component.text(miniText);
        }
    }

    private static int parseNonNegativeInt(String s, int start, int end) {
        int val = 0;
        for (int k = start; k < end; k++) {
            char c = s.charAt(k);
            if (c < '0' || c > '9') {
                return -1;
            }
            val = val * 10 + (c - '0');
        }
        return val;
    }

    private static String plainString(@Nullable Object arg) {
        if (arg == null) return "";
        if (arg instanceof Component c) {
            return PLAIN.serialize(c);
        }
        return String.valueOf(arg);
    }

    private static String escapeTagAttribute(String raw) {
        if (raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == '\'' || c == '"' || c == '<' || c == '>') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
