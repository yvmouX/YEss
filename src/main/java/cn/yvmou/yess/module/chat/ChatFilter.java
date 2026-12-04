package cn.yvmou.yess.module.chat;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 线程安全的敏感词过滤器，支持普通关键词与 {@code regex:} 正则规则，支持替换（REPLACE）与拦截（BLOCK）两种模式。
 */
public final class ChatFilter {

    private static final String REGEX_PREFIX = "regex:";

    public record FilterResult(
            boolean matched,
            boolean blocked,
            @NotNull String output,
            @Nullable String matchedRule
    ) {
    }

    private record Rule(@NotNull String raw, @NotNull Pattern pattern) {
    }

    private final ChatConfig.FilterSettings settings;
    private final List<Rule> rules;

    public ChatFilter(@NotNull ChatConfig.FilterSettings settings) {
        this.settings = settings;
        this.rules = compileRules(settings);
    }

    @NotNull
    public FilterResult filter(@NotNull String input) {
        if (!settings.enabled() || rules.isEmpty() || input.isEmpty()) {
            return new FilterResult(false, false, input, null);
        }

        String current = input;
        boolean matchedAny = false;
        String firstMatched = null;

        for (Rule rule : rules) {
            Matcher matcher = rule.pattern().matcher(current);
            if (!matcher.find()) {
                continue;
            }
            matchedAny = true;
            if (firstMatched == null) {
                firstMatched = rule.raw();
            }
            if (settings.mode() == ChatConfig.FilterMode.BLOCK) {
                return new FilterResult(true, true, input, firstMatched);
            }

            StringBuilder sb = new StringBuilder(current.length());
            matcher.reset();
            int lastEnd = 0;
            while (matcher.find()) {
                sb.append(current, lastEnd, matcher.start());
                int matchedLen = Math.max(1, matcher.end() - matcher.start());
                sb.append(buildMask(matchedLen));
                lastEnd = matcher.end();
            }
            sb.append(current, lastEnd, current.length());
            current = sb.toString();
        }

        return new FilterResult(matchedAny, false, current, firstMatched);
    }

    @NotNull
    private String buildMask(int matchedLength) {
        String replacement = settings.replacement();
        if (replacement.isEmpty()) {
            return "";
        }
        if (settings.maskLength() && replacement.length() == 1) {
            return replacement.repeat(matchedLength);
        }
        return replacement;
    }

    private static List<Rule> compileRules(ChatConfig.FilterSettings settings) {
        List<Rule> compiled = new ArrayList<>();
        int flags = settings.caseInsensitive()
                ? (Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                : 0;

        for (String entry : settings.words()) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            try {
                Pattern pattern;
                if (trimmed.regionMatches(true, 0, REGEX_PREFIX, 0, REGEX_PREFIX.length())) {
                    String regex = trimmed.substring(REGEX_PREFIX.length()).trim();
                    if (regex.isEmpty()) {
                        continue;
                    }
                    pattern = Pattern.compile(regex, flags);
                } else {
                    pattern = Pattern.compile(Pattern.quote(trimmed), flags);
                }
                compiled.add(new Rule(trimmed, pattern));
            } catch (PatternSyntaxException ignored) {
                // 跳过无效正则，防止单个坏配置导致整个聊天模块崩溃
            }
        }
        return List.copyOf(compiled);
    }
}
