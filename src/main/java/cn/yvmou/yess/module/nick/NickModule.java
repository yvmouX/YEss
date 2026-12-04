package cn.yvmou.yess.module.nick;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 跨服玩家昵称模块（{@code nick}）。
 * <p>
 * 特性：
 * <ul>
 *     <li>持久化至核心 {@code player_kv}（namespace={@code "nick"}, key={@code "nickname"}），同步内存缓存与跨服广播刷新。</li>
 *     <li>支持 {@code /nick <nickname|off> [player]} 与 {@code /realname <query>} 模糊反查在线玩家真名。</li>
 *     <li>完整校验可视长度、允许字符正则、敏感词黑名单、防冒充其他玩家名与防重名。</li>
 *     <li>自动应用 {@link Player#displayName(Component)} 与可选 {@link Player#playerListName(Component)}，并注册 PAPI {@code %yess_nick%}。</li>
 * </ul>
 * </p>
 */
public final class NickModule extends EssModule {

    public static final String KV_KEY_NICKNAME = "nickname";
    public static final String PERM_USE = "yess.nick.use";
    public static final String PERM_OTHERS = "yess.nick.others";
    public static final String PERM_COLOR = "yess.nick.color";
    public static final String PERM_MINIMESSAGE = "yess.nick.minimessage";
    public static final String PERM_REALNAME = "yess.nick.realname";

    public static final String ACTION_SYNC = "sync";
    public static final String ACTION_CLEAR = "clear";

    private static final Set<String> CLEAR_KEYWORDS = Set.of("off", "reset", "clear");

    private final Map<UUID, String> rawNickCache = new ConcurrentHashMap<>();
    private final Map<UUID, String> plainNickCache = new ConcurrentHashMap<>();
    private volatile NickConfig config = NickConfig.defaults();

    public NickModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.NICK, "跨服昵称", "跨服玩家昵称管理、反查真名、格式校验与显示同步");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.config = NickConfig.from(moduleConfig());

        context.registerListener(new NickListener());
        context.registerCommand(buildNickCommand());
        context.registerCommand(buildRealnameCommand());

        registerPlaceholder("nick", this::resolveNickPlaceholder);
        registerPlaceholder("nick_plain", this::resolvePlainNickPlaceholder);

        subscribeCrossServer(ACTION_SYNC, this::handleCrossServerSync);
        subscribeCrossServer(ACTION_CLEAR, this::handleCrossServerClear);

        // 异步预热全服昵称缓存，并为当前已在线的本地玩家应用昵称
        storage().findAllByKvKeyAsync(getId(), KV_KEY_NICKNAME).whenComplete((allNicks, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "预加载昵称缓存失败", err);
                return;
            }
            if (allNicks != null) {
                for (Map.Entry<UUID, String> entry : allNicks.entrySet()) {
                    putCache(entry.getKey(), entry.getValue());
                }
            }
            for (Player online : Bukkit.getOnlinePlayers()) {
                String cached = rawNickCache.get(online.getUniqueId());
                if (cached != null) {
                    applyNicknameToPlayer(online, cached);
                }
            }
        });
    }

    @Override
    protected void onModuleReload() {
        this.config = NickConfig.from(moduleConfig());
        for (Player online : Bukkit.getOnlinePlayers()) {
            String raw = rawNickCache.get(online.getUniqueId());
            if (raw != null) {
                applyNicknameToPlayer(online, raw);
            } else {
                resetPlayerDisplay(online);
            }
        }
    }

    @Override
    protected void onModuleDisable() {
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (rawNickCache.containsKey(online.getUniqueId())) {
                resetPlayerDisplay(online, false);
            }
        }
        rawNickCache.clear();
        plainNickCache.clear();
    }

    // =========================================================================
    // 命令构建
    // =========================================================================

    private CommandNode buildNickCommand() {
        Argument<String> nickArg = Argument.string("nickname")
                .suggests((sender, ctx, current) -> suggestNickArgument(current));
        Argument<String> targetArg = Argument.string("player")
                .optional()
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("nick")
                .aliases("nickname")
                .description("设置或重置跨服玩家昵称")
                .permission(PERM_USE)
                .executes((sender, ctx) -> send(sender, "usage-nick"))
                .then(CommandNode.argument(nickArg)
                        .executes(this::handleNickCommand)
                        .then(CommandNode.argument(targetArg)
                                .executes(this::handleNickCommand)));
    }

    private CommandNode buildRealnameCommand() {
        Argument<String> queryArg = Argument.greedyString("query")
                .suggests((sender, ctx, current) -> suggestRealnameQueries(current));

        return CommandNode.literal("realname")
                .aliases("rn")
                .description("按昵称反查在线玩家真实用户名")
                .permission(PERM_REALNAME)
                .executes((sender, ctx) -> send(sender, "usage-realname"))
                .then(CommandNode.argument(queryArg)
                        .executes(this::handleRealnameCommand));
    }

    private List<String> suggestNickArgument(String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> list = new ArrayList<>();
        if ("off".startsWith(prefix)) {
            list.add("off");
        }
        return list;
    }

    private List<String> suggestRealnameQueries(String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (NetworkPlayer np : networkPlayers().getOnlinePlayers()) {
            String plain = plainNickCache.get(np.uuid());
            if (plain != null && plain.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(plain);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    // =========================================================================
    // /nick 执行逻辑
    // =========================================================================

    private void handleNickCommand(CommandSender sender, CommandContext ctx) {
        String rawInput = ctx.getRequired("nickname");
        String targetNameArg = ctx.get("player");

        boolean settingOther = targetNameArg != null && !targetNameArg.isBlank()
                && (!(sender instanceof Player p) || !p.getName().equalsIgnoreCase(targetNameArg));

        if (settingOther) {
            if (!requirePermission(sender, PERM_OTHERS)) {
                return;
            }
        } else if (!(sender instanceof Player)) {
            send(sender, "usage-nick");
            return;
        }

        boolean clearing = CLEAR_KEYWORDS.contains(rawInput.trim().toLowerCase(Locale.ROOT));
        if (clearing) {
            resolveTarget(sender, targetNameArg).thenAccept(optTarget -> {
                if (optTarget.isEmpty()) {
                    sendCore(sender, "common.player-not-found", targetNameArg == null ? sender.getName() : targetNameArg);
                    return;
                }
                TargetRef target = optTarget.get();
                clearNickname(sender, target, settingOther);
            });
            return;
        }

        boolean allowColor = hasPermission(sender, PERM_COLOR);
        boolean allowMini = hasPermission(sender, PERM_MINIMESSAGE);
        NickConfig cfg = this.config;
        NickValidator.ValidationResult validation = cfg.validator().validate(rawInput, allowColor, allowMini);
        if (!validation.valid()) {
            sendValidationError(sender, validation);
            return;
        }

        String normalizedRaw = rawInput.trim();
        String plainNick = validation.plainText();
        assert plainNick != null;

        resolveTarget(sender, targetNameArg).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetNameArg == null ? sender.getName() : targetNameArg);
                return;
            }
            TargetRef target = optTarget.get();

            // 1. 防止重名昵称（可选）
            if (cfg.preventDuplicate() && isDuplicateNickname(target.uuid(), plainNick)) {
                send(sender, "duplicate-nick", plainNick);
                return;
            }

            // 2. 防止冒充其他玩家真实用户名（先查全网在线，再异步查玩家档案库）
            if (cfg.preventImpersonation()) {
                Optional<NetworkPlayer> onlineMatch = networkPlayers().findPlayer(plainNick);
                if (onlineMatch.isPresent() && !onlineMatch.get().uuid().equals(target.uuid())) {
                    send(sender, "impersonation", onlineMatch.get().name());
                    return;
                }
                profiles().findByName(plainNick).whenComplete((optProfile, err) -> {
                    if (err == null && optProfile.isPresent() && !optProfile.get().uuid().equals(target.uuid())) {
                        send(sender, "impersonation", optProfile.get().name());
                        return;
                    }
                    persistAndApplyNickname(sender, target, normalizedRaw, plainNick, settingOther);
                });
            } else {
                persistAndApplyNickname(sender, target, normalizedRaw, plainNick, settingOther);
            }
        });
    }

    private void persistAndApplyNickname(
            CommandSender sender,
            TargetRef target,
            String rawNick,
            String plainNick,
            boolean settingOther
    ) {
        setPlayerKv(target.uuid(), KV_KEY_NICKNAME, rawNick).whenComplete((v, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.SEVERE, "保存玩家昵称失败: " + target.name(), err);
                sendCore(sender, "common.internal-error");
                return;
            }
            putCache(target.uuid(), rawNick);

            Player local = Bukkit.getPlayer(target.uuid());
            if (local != null && local.isOnline()) {
                applyNicknameToPlayer(local, rawNick);
            }

            publishCrossServer(ACTION_SYNC, b -> b
                    .put("uuid", target.uuid())
                    .put("rawNick", rawNick)
                    .put("plainNick", plainNick));

            Component rendered = NickValidator.renderStored(rawNick, config.nicknamePrefix());
            if (settingOther) {
                send(sender, "set-other", target.name(), rendered);
                if (local != null && local.isOnline() && !local.equals(sender)) {
                    send(local, "set-by-other", sender.getName(), rendered);
                }
            } else {
                send(sender, "set-self", rendered);
            }
        });
    }

    private void clearNickname(CommandSender sender, TargetRef target, boolean settingOther) {
        deletePlayerKv(target.uuid(), KV_KEY_NICKNAME).whenComplete((deleted, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.SEVERE, "清除玩家昵称失败: " + target.name(), err);
                sendCore(sender, "common.internal-error");
                return;
            }
            removeCache(target.uuid());

            Player local = Bukkit.getPlayer(target.uuid());
            if (local != null && local.isOnline()) {
                resetPlayerDisplay(local);
            }

            publishCrossServer(ACTION_CLEAR, b -> b.put("uuid", target.uuid()));

            if (settingOther) {
                send(sender, "clear-other", target.name());
                if (local != null && local.isOnline() && !local.equals(sender)) {
                    send(local, "clear-by-other", sender.getName());
                }
            } else {
                send(sender, "clear-self");
            }
        });
    }

    // =========================================================================
    // /realname 执行逻辑
    // =========================================================================

    private void handleRealnameCommand(CommandSender sender, CommandContext ctx) {
        String rawQuery = ctx.getRequired("query");
        String query = rawQuery.trim();
        if (query.isEmpty()) {
            send(sender, "usage-realname");
            return;
        }
        String queryLower = query.toLowerCase(Locale.ROOT);

        // 汇总本服与全网在线玩家（以 UUID 去重）
        Map<UUID, OnlineCandidate> candidates = new LinkedHashMap<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            candidates.put(p.getUniqueId(), new OnlineCandidate(p.getUniqueId(), p.getName(), serverId()));
        }
        for (NetworkPlayer np : networkPlayers().getOnlinePlayers()) {
            candidates.putIfAbsent(np.uuid(), new OnlineCandidate(np.uuid(), np.name(), np.server()));
        }

        List<RealnameMatch> matches = new ArrayList<>();
        for (OnlineCandidate candidate : candidates.values()) {
            String rawNick = rawNickCache.get(candidate.uuid());
            String plainNick = plainNickCache.get(candidate.uuid());
            boolean matchedByNick = plainNick != null && plainNick.toLowerCase(Locale.ROOT).contains(queryLower);
            boolean matchedByReal = candidate.name().toLowerCase(Locale.ROOT).contains(queryLower);
            if (matchedByNick || matchedByReal) {
                Component displayComp = rawNick != null
                        ? NickValidator.renderStored(rawNick, config.nicknamePrefix())
                        : Component.text(candidate.name());
                matches.add(new RealnameMatch(candidate.name(), displayComp, candidate.server(), matchedByNick));
            }
        }

        if (matches.isEmpty()) {
            send(sender, "realname-not-found", query);
            return;
        }

        matches.sort(Comparator.comparing(RealnameMatch::matchedByNick).reversed()
                .thenComparing(RealnameMatch::realName, String.CASE_INSENSITIVE_ORDER));

        sendPlain(sender, "realname-header", query, matches.size());
        for (RealnameMatch match : matches) {
            sendPlain(sender, "realname-entry", match.displayNick(), match.realName(), match.server());
        }
    }

    // =========================================================================
    // 跨服同步与玩家事件
    // =========================================================================

    private void handleCrossServerSync(@NotNull CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        String rawNick = msg.getString("rawNick");
        if (uuid == null || rawNick == null || rawNick.isBlank()) {
            return;
        }
        putCache(uuid, rawNick);
        Player local = Bukkit.getPlayer(uuid);
        if (local != null && local.isOnline()) {
            applyNicknameToPlayer(local, rawNick);
        }
    }

    private void handleCrossServerClear(@NotNull CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        if (uuid == null) {
            return;
        }
        removeCache(uuid);
        Player local = Bukkit.getPlayer(uuid);
        if (local != null && local.isOnline()) {
            resetPlayerDisplay(local);
        }
    }

    private final class NickListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerJoin(PlayerJoinEvent event) {
            Player player = event.getPlayer();
            UUID uuid = player.getUniqueId();

            String cached = rawNickCache.get(uuid);
            if (cached != null) {
                applyNicknameToPlayer(player, cached);
            }

            // 异步从数据库读取权威昵称，保障跨服或重启后数据最新
            getPlayerKv(uuid, KV_KEY_NICKNAME).whenComplete((optNick, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING, "加载玩家昵称失败: " + player.getName(), err);
                    return;
                }
                if (optNick.isPresent() && !optNick.get().isBlank()) {
                    putCache(uuid, optNick.get());
                    applyNicknameToPlayer(player, optNick.get());
                } else if (cached != null) {
                    removeCache(uuid);
                    resetPlayerDisplay(player);
                }
            });
        }
    }

    // =========================================================================
    // PAPI 与显示应用（严格遵循 Folia/Canvas 实体线程安全）
    // =========================================================================

    @NotNull
    private String resolveNickPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "";
        }
        String raw = rawNickCache.get(player.getUniqueId());
        if (raw != null && !raw.isBlank()) {
            return NickValidator.renderStoredLegacy(raw, config.nicknamePrefix());
        }
        String name = player.getName();
        return name == null ? "" : name;
    }

    @NotNull
    private String resolvePlainNickPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "";
        }
        String plain = plainNickCache.get(player.getUniqueId());
        if (plain != null && !plain.isBlank()) {
            return plain;
        }
        String name = player.getName();
        return name == null ? "" : name;
    }

    private void applyNicknameToPlayer(@NotNull Player player, @NotNull String rawNick) {
        NickConfig cfg = this.config;
        Component rendered = NickValidator.renderStored(rawNick, cfg.nicknamePrefix());
        runOnPlayer(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (cfg.applyDisplayName()) {
                player.displayName(rendered);
            }
            if (cfg.applyTabListName()) {
                player.playerListName(rendered);
            }
        });
    }

    private void resetPlayerDisplay(@NotNull Player player) {
        resetPlayerDisplay(player, true);
    }

    /**
     * 恢复玩家原始显示名。
     * <p>
     * {@code trackInContext == false} 时直接走 {@link #scheduler()}，用于 {@link #onModuleDisable()}
     * 停用恢复场景，避免刚排队的恢复任务被随后触发的 {@code ModuleContext#cleanup()} 立即取消。
     * </p>
     */
    private void resetPlayerDisplay(@NotNull Player player, boolean trackInContext) {
        NickConfig cfg = this.config;
        Runnable action = () -> {
            if (!player.isOnline()) {
                return;
            }
            if (cfg.applyDisplayName()) {
                player.displayName(null);
            }
            if (cfg.applyTabListName()) {
                player.playerListName(null);
            }
        };
        if (trackInContext) {
            runOnPlayer(player, action);
        } else {
            scheduler().runTask(player, action);
        }
    }

    private void runOnPlayer(@NotNull Player player, @NotNull Runnable action) {
        ModuleContext ctx = getContext();
        if (ctx != null) {
            ctx.runTask(player, action);
        } else {
            scheduler().runTask(player, action);
        }
    }

    // =========================================================================
    // 内部辅助方法
    // =========================================================================

    @Nullable
    public String getCachedRawNickname(@NotNull UUID uuid) {
        return rawNickCache.get(uuid);
    }

    @Nullable
    public String getCachedPlainNickname(@NotNull UUID uuid) {
        return plainNickCache.get(uuid);
    }

    private void putCache(@NotNull UUID uuid, @NotNull String rawNick) {
        rawNickCache.put(uuid, rawNick);
        plainNickCache.put(uuid, NickValidator.extractPlain(rawNick));
    }

    private void removeCache(@NotNull UUID uuid) {
        rawNickCache.remove(uuid);
        plainNickCache.remove(uuid);
    }

    private boolean isDuplicateNickname(@NotNull UUID targetUuid, @NotNull String plainNick) {
        for (Map.Entry<UUID, String> entry : plainNickCache.entrySet()) {
            if (!entry.getKey().equals(targetUuid) && entry.getValue().equalsIgnoreCase(plainNick)) {
                return true;
            }
        }
        return false;
    }

    private CompletableFuture<Optional<TargetRef>> resolveTarget(CommandSender sender, @Nullable String targetName) {
        if (targetName == null || targetName.isBlank()) {
            if (sender instanceof Player p) {
                return CompletableFuture.completedFuture(Optional.of(new TargetRef(p.getUniqueId(), p.getName())));
            }
            return CompletableFuture.completedFuture(Optional.empty());
        }
        Player local = Bukkit.getPlayerExact(targetName);
        if (local != null) {
            return CompletableFuture.completedFuture(Optional.of(new TargetRef(local.getUniqueId(), local.getName())));
        }
        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(targetName);
        if (remote.isPresent()) {
            return CompletableFuture.completedFuture(Optional.of(new TargetRef(remote.get().uuid(), remote.get().name())));
        }
        return profiles().findByName(targetName)
                .thenApply(opt -> opt.map(p -> new TargetRef(p.uuid(), p.name())));
    }

    private void sendValidationError(CommandSender sender, NickValidator.ValidationResult result) {
        if (result.errorCode() == null) {
            return;
        }
        switch (result.errorCode()) {
            case EMPTY -> send(sender, "error-empty");
            case RAW_TOO_LONG -> send(sender, "error-raw-too-long", result.detail());
            case NO_COLOR_PERMISSION -> send(sender, "error-no-color-permission");
            case NO_MINIMESSAGE_PERMISSION -> send(sender, "error-no-minimessage-permission");
            case TOO_SHORT -> send(sender, "error-too-short", result.detail());
            case TOO_LONG -> send(sender, "error-too-long", result.detail());
            case INVALID_CHARACTERS -> send(sender, "error-invalid-chars");
            case BLACKLISTED -> send(sender, "error-blacklisted", result.detail());
        }
    }

    private record TargetRef(@NotNull UUID uuid, @NotNull String name) {
    }

    private record OnlineCandidate(@NotNull UUID uuid, @NotNull String name, @NotNull String server) {
    }

    private record RealnameMatch(
            @NotNull String realName,
            @NotNull Component displayNick,
            @NotNull String server,
            boolean matchedByNick
    ) {
    }

    private record NickConfig(
            @NotNull NickValidator validator,
            boolean preventImpersonation,
            boolean preventDuplicate,
            @NotNull String nicknamePrefix,
            boolean applyDisplayName,
            boolean applyTabListName
    ) {
        static NickConfig defaults() {
            return new NickConfig(
                    new NickValidator(2, 16, 64, "^[\\p{L}\\p{N}_\\-]+$", List.of("admin", "owner", "op", "staff", "console")),
                    true,
                    true,
                    "",
                    true,
                    true
            );
        }

        static NickConfig from(@NotNull FileConfiguration cfg) {
            int minLen = cfg.getInt("validation.min-length", 2);
            int maxLen = cfg.getInt("validation.max-length", 16);
            int maxRawLen = cfg.getInt("validation.max-raw-length", 64);
            String regex = cfg.getString("validation.allowed-pattern", "^[\\p{L}\\p{N}_\\-]+$");
            List<String> blacklist = cfg.getStringList("validation.blacklist");
            boolean preventImpersonation = cfg.getBoolean("validation.prevent-impersonation", true);
            boolean preventDuplicate = cfg.getBoolean("validation.prevent-duplicate", true);
            String prefix = cfg.getString("display.prefix", "");
            boolean applyDisplay = cfg.getBoolean("display.apply-display-name", true);
            boolean applyTab = cfg.getBoolean("display.apply-tab-list-name", true);
            return new NickConfig(
                    new NickValidator(minLen, maxLen, maxRawLen, regex, blacklist),
                    preventImpersonation,
                    preventDuplicate,
                    prefix == null ? "" : prefix,
                    applyDisplay,
                    applyTab
            );
        }
    }
}
