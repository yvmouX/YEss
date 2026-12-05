package cn.yvmou.yess.module.team;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * YEss {@code team} 模块：基于 UUID 主键重构的跨服小队系统。
 * <p>
 * 支持 {@code /team create|invite|accept|deny|leave|kick|promote|disband|info|ff|chat}
 * 与 {@code /tc <msg...>} 跨服小队聊天、全向队内免伤、实时跨服缓存同步以及
 * {@code %yess_team_name%}、{@code %yess_team_role%}、{@code %yess_team_size%} 占位符。
 * </p>
 */
public final class TeamModule extends EssModule implements Listener {

    public static final String PERM_USE = "yess.team.use";
    public static final String PERM_CHAT_COLOR = "yess.team.chat.color";

    public static final String ACTION_TEAM_SYNC = "team_sync";
    public static final String ACTION_TEAM_DISBAND = "team_disband";
    public static final String ACTION_TEAM_INVITE = "team_invite";
    public static final String ACTION_TEAM_INVITE_DENIED = "team_invite_denied";
    public static final String ACTION_TEAM_CHAT = "team_chat";
    public static final String ACTION_TEAM_NOTIFY = "team_notify";

    private static final LegacyComponentSerializer AMPERSAND_LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    private TeamRepository repository;
    private final TeamCache cache = new TeamCache();
    private final Map<UUID, Map<UUID, TeamInvite>> pendingInvites = new ConcurrentHashMap<>();
    private TeamFriendlyFireListener friendlyFireListener;

    private volatile Pattern namePattern = Pattern.compile("^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$");

    public TeamModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.TEAM, "跨服小队系统", "UUID 重构的跨服小队、全向队内免伤、小队聊天与 PAPI 占位符");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        TeamRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new TeamRepository(storage());
        this.friendlyFireListener = new TeamFriendlyFireListener(this);
        compileNamePattern();

        context.registerListener(this);
        context.registerListener(friendlyFireListener);
        context.registerCommand(buildTeamCommand());
        context.registerCommand(buildTeamChatShortcutCommand());

        registerPlaceholder("team_name", player -> {
            if (player == null) {
                return moduleConfig().getString("papi.no-team", "");
            }
            TeamData team = cache.getTeamByPlayer(player.getUniqueId());
            return team == null ? moduleConfig().getString("papi.no-team", "") : team.name();
        });
        registerPlaceholder("team_role", player -> {
            if (player == null) {
                return moduleConfig().getString("papi.no-role", "");
            }
            TeamData team = cache.getTeamByPlayer(player.getUniqueId());
            if (team == null) {
                return moduleConfig().getString("papi.no-role", "");
            }
            TeamRole role = team.roleOf(player.getUniqueId());
            if (role == TeamRole.LEADER) {
                return moduleConfig().getString("papi.role-leader", "LEADER");
            }
            if (role == TeamRole.MEMBER) {
                return moduleConfig().getString("papi.role-member", "MEMBER");
            }
            return moduleConfig().getString("papi.no-role", "");
        });
        registerPlaceholder("team_size", player -> {
            if (player == null) {
                return "0";
            }
            TeamData team = cache.getTeamByPlayer(player.getUniqueId());
            return team == null ? "0" : String.valueOf(team.size());
        });

        subscribeCrossServer(ACTION_TEAM_SYNC, this::onRemoteTeamSync);
        subscribeCrossServer(ACTION_TEAM_DISBAND, this::onRemoteTeamDisband);
        subscribeCrossServer(ACTION_TEAM_INVITE, this::onRemoteTeamInvite);
        subscribeCrossServer(ACTION_TEAM_INVITE_DENIED, this::onRemoteTeamInviteDenied);
        subscribeCrossServer(ACTION_TEAM_CHAT, this::onRemoteTeamChat);
        subscribeCrossServer(ACTION_TEAM_NOTIFY, this::onRemoteTeamNotify);

        // 异步预热所有小队缓存
        repository.loadAllTeamsAsync().thenAccept(cache::replaceAll).exceptionally(ex -> {
            plugin().getLogger().log(Level.WARNING, "预热小队缓存失败", ex);
            return null;
        });
    }

    @Override
    protected void onModuleReload() {
        compileNamePattern();
    }

    @Override
    protected void onModuleDisable() {
        if (friendlyFireListener != null) {
            friendlyFireListener.clearState();
        }
        pendingInvites.clear();
        cache.clear();
    }

    @NotNull
    public TeamRepository repository() {
        return repository;
    }

    @NotNull
    public TeamCache cache() {
        return cache;
    }

    @NotNull
    public TeamFriendlyFireListener friendlyFireListener() {
        return friendlyFireListener;
    }

    void sendFriendlyFireBlockedNotice(@NotNull Player attacker) {
        sendActionBar(attacker, "friendly-fire-blocked");
    }

    private void compileNamePattern() {
        String raw = moduleConfig().getString("name.pattern", "^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$");
        try {
            this.namePattern = Pattern.compile(raw == null || raw.isBlank() ? "^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$" : raw);
        } catch (Exception ignored) {
            this.namePattern = Pattern.compile("^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        repository.loadTeamByPlayerAsync(uuid).thenAccept(opt -> opt.ifPresent(cache::putTeam));
    }

    // =========================================================================
    // 命令构建：/team 与 /tc
    // =========================================================================

    @NotNull
    private CommandNode buildTeamCommand() {
        Argument<String> newNameArg = Argument.string("name");
        Argument<String> inviteTargetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestNetworkPlayers(sender, current));
        Argument<String> memberTargetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestTeamMembers(sender, current));
        Argument<String> inviteTeamArg = Argument.string("team")
                .suggests((sender, ctx, current) -> suggestPendingInviteTeams(sender, current));
        Argument<String> infoTeamArg = Argument.string("team")
                .suggests((sender, ctx, current) -> suggestAllTeams(current));
        Argument<String> chatMsgArg = Argument.greedyString("message");

        return CommandNode.literal("team")
                .aliases("party")
                .description("跨服小队管理主命令")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes(this::handleHelp)
                .then(CommandNode.literal("help")
                        .permission(PERM_USE)
                        .executes(this::handleHelp))
                .then(CommandNode.literal("create")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(newNameArg)
                                .permission(PERM_USE)
                                .executes(this::handleCreate)))
                .then(CommandNode.literal("invite")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(inviteTargetArg)
                                .permission(PERM_USE)
                                .executes(this::handleInvite)))
                .then(CommandNode.literal("accept")
                        .permission(PERM_USE)
                        .executes((sender, ctx) -> handleAccept(sender, null))
                        .then(CommandNode.argument(inviteTeamArg)
                                .permission(PERM_USE)
                                .executes((sender, ctx) -> handleAccept(sender, ctx.getRequired("team")))))
                .then(CommandNode.literal("deny")
                        .permission(PERM_USE)
                        .executes((sender, ctx) -> handleDeny(sender, null))
                        .then(CommandNode.argument(inviteTeamArg)
                                .permission(PERM_USE)
                                .executes((sender, ctx) -> handleDeny(sender, ctx.getRequired("team")))))
                .then(CommandNode.literal("leave")
                        .permission(PERM_USE)
                        .executes(this::handleLeave))
                .then(CommandNode.literal("kick")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(memberTargetArg)
                                .permission(PERM_USE)
                                .executes(this::handleKick)))
                .then(CommandNode.literal("promote")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(memberTargetArg)
                                .permission(PERM_USE)
                                .executes(this::handlePromote)))
                .then(CommandNode.literal("disband")
                        .permission(PERM_USE)
                        .executes(this::handleDisband))
                .then(CommandNode.literal("info")
                        .permission(PERM_USE)
                        .executes((sender, ctx) -> handleInfo(sender, null))
                        .then(CommandNode.argument(infoTeamArg)
                                .permission(PERM_USE)
                                .executes((sender, ctx) -> handleInfo(sender, ctx.getRequired("team")))))
                .then(CommandNode.literal("ff")
                        .permission(PERM_USE)
                        .executes(this::handleToggleFriendlyFire))
                .then(CommandNode.literal("chat")
                        .aliases("c")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(chatMsgArg)
                                .permission(PERM_USE)
                                .executes(this::handleTeamChat)));
    }

    @NotNull
    private CommandNode buildTeamChatShortcutCommand() {
        Argument<String> msgArg = Argument.greedyString("message");
        return CommandNode.literal("tc")
                .aliases("teamchat", "pc")
                .description("向小队发送跨服聊天消息")
                .permission(PERM_USE)
                .permissionDefault("true")
                .then(CommandNode.argument(msgArg)
                        .permission(PERM_USE)
                        .executes(this::handleTeamChat));
    }

    // =========================================================================
    // 命令执行逻辑
    // =========================================================================

    private void handleHelp(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        sendPlain(sender, "help-header");
        sendPlain(sender, "help-line", "/team create <队名>", "创建新小队");
        sendPlain(sender, "help-line", "/team invite <玩家>", "邀请在线玩家（支持跨服）");
        sendPlain(sender, "help-line", "/team accept [队名]", "接受小队邀请");
        sendPlain(sender, "help-line", "/team deny [队名]", "拒绝小队邀请");
        sendPlain(sender, "help-line", "/team leave", "离开当前小队");
        sendPlain(sender, "help-line", "/team kick <玩家>", "（队长）移出队员");
        sendPlain(sender, "help-line", "/team promote <玩家>", "（队长）转让队长职位");
        sendPlain(sender, "help-line", "/team disband", "（队长）解散小队");
        sendPlain(sender, "help-line", "/team info [队名]", "查看小队详情与成员在线状态");
        sendPlain(sender, "help-line", "/team ff", "（队长）切换队内免伤开关");
        sendPlain(sender, "help-line", "/team chat <消息> / /tc <消息>", "发送跨服小队聊天");
        sendPlain(sender, "help-footer");
    }

    private void handleCreate(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String name = ((String) ctx.getRequired("name")).trim();
        int minLen = Math.max(1, moduleConfig().getInt("name.min-length", 2));
        int maxLen = Math.min(32, Math.max(minLen, moduleConfig().getInt("name.max-length", 16)));
        if (name.length() < minLen || name.length() > maxLen || !namePattern.matcher(name).matches()) {
            send(player, "invalid-name", minLen, maxLen);
            return;
        }

        TeamData existing = cache.getTeamByPlayer(player.getUniqueId());
        if (existing != null) {
            send(player, "already-in-team", existing.name());
            return;
        }
        if (cache.getTeamByName(name) != null) {
            send(player, "name-taken", name);
            return;
        }

        boolean defaultFf = moduleConfig().getBoolean("default-friendly-fire", false);
        repository.createTeamAsync(name, player.getUniqueId(), defaultFf).thenAccept(res -> {
            switch (res.status()) {
                case OK -> {
                    TeamData created = res.team();
                    if (created != null) {
                        cache.putTeam(created);
                        broadcastTeamSync(created);
                        send(player, "created", created.name(),
                                created.friendlyFire() ? component(player, "info-ff-on") : component(player, "info-ff-off"));
                    }
                }
                case ALREADY_IN_TEAM -> {
                    TeamData cur = cache.getTeamByPlayer(player.getUniqueId());
                    send(player, "already-in-team", cur != null ? cur.name() : "");
                }
                case NAME_TAKEN -> send(player, "name-taken", name);
                default -> sendCore(player, "common.internal-error");
            }
        }).exceptionally(ex -> {
            sendCore(player, "common.internal-error");
            return null;
        });
    }

    private void handleInvite(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (!team.isLeader(player.getUniqueId())) {
            send(player, "not-leader");
            return;
        }
        int maxSize = maxTeamSize();
        if (team.size() >= maxSize) {
            send(player, "team-full", maxSize);
            return;
        }

        String targetInput = ctx.getRequired("player");
        Optional<NetworkPlayer> targetOpt = resolveOnlineNetworkPlayer(targetInput);
        if (targetOpt.isEmpty()) {
            sendCore(player, "common.player-offline", targetInput);
            return;
        }
        NetworkPlayer target = targetOpt.get();
        if (target.uuid().equals(player.getUniqueId())) {
            send(player, "cannot-invite-self");
            return;
        }
        if (cache.getTeamByPlayer(target.uuid()) != null) {
            send(player, "target-already-in-team", target.name());
            return;
        }

        int expireSec = Math.max(10, moduleConfig().getInt("invite-expire-seconds", 60));
        long now = System.currentTimeMillis();
        long expiresAt = now + expireSec * 1000L;
        TeamInvite invite = new TeamInvite(
                team.teamId(), team.name(),
                player.getUniqueId(), player.getName(), serverId(),
                target.uuid(), now, expiresAt
        );

        Player localTarget = Bukkit.getPlayer(target.uuid());
        if (localTarget != null && localTarget.isOnline()) {
            recordAndDeliverInvite(localTarget, invite);
            send(player, "invite-sent", target.name(), team.name(), expireSec);
        } else if (crossServer().isEnabled()) {
            publishCrossServerTo(target.server(), ACTION_TEAM_INVITE, b -> b
                    .put("teamId", invite.teamId())
                    .put("teamName", invite.teamName())
                    .put("inviterUuid", invite.inviterUuid())
                    .put("inviterName", invite.inviterName())
                    .put("inviterServer", invite.inviterServer())
                    .put("targetUuid", invite.targetUuid())
                    .put("createdAt", invite.createdAt())
                    .put("expiresAt", invite.expiresAt()));
            send(player, "invite-sent", target.name(), team.name(), expireSec);
        } else {
            sendCore(player, "common.player-offline", targetInput);
        }
    }

    private void handleAccept(@NotNull CommandSender sender, @Nullable String teamNameOpt) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        TeamData current = cache.getTeamByPlayer(uuid);
        if (current != null) {
            send(player, "already-in-team", current.name());
            return;
        }

        TeamInvite invite = findPendingInvite(uuid, teamNameOpt);
        if (invite == null) {
            if (teamNameOpt != null && !teamNameOpt.isBlank()) {
                send(player, "invite-not-found", teamNameOpt);
            } else {
                send(player, "no-pending-invite");
            }
            return;
        }
        removePendingInvite(uuid, invite.teamId());

        int maxSize = maxTeamSize();
        repository.addMemberAsync(invite.teamId(), uuid, maxSize).thenAccept(res -> {
            switch (res.status()) {
                case OK -> {
                    TeamData updated = res.team();
                    if (updated != null) {
                        cache.putTeam(updated);
                        broadcastTeamSync(updated);
                        broadcastTeamNotification(updated, "joined", player.getName(), updated.name());
                    }
                }
                case ALREADY_IN_TEAM -> {
                    TeamData cur = cache.getTeamByPlayer(uuid);
                    send(player, "already-in-team", cur != null ? cur.name() : "");
                }
                case TEAM_NOT_FOUND -> send(player, "team-not-found", invite.teamName());
                case TEAM_FULL -> send(player, "team-full", maxSize);
                default -> sendCore(player, "common.internal-error");
            }
        }).exceptionally(ex -> {
            sendCore(player, "common.internal-error");
            return null;
        });
    }

    private void handleDeny(@NotNull CommandSender sender, @Nullable String teamNameOpt) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        TeamInvite invite = findPendingInvite(uuid, teamNameOpt);
        if (invite == null) {
            if (teamNameOpt != null && !teamNameOpt.isBlank()) {
                send(player, "invite-not-found", teamNameOpt);
            } else {
                send(player, "no-pending-invite");
            }
            return;
        }
        removePendingInvite(uuid, invite.teamId());
        send(player, "invite-denied", invite.teamName());

        Player localInviter = Bukkit.getPlayer(invite.inviterUuid());
        if (localInviter != null && localInviter.isOnline()) {
            send(localInviter, "invite-denied-notify", player.getName());
        } else if (crossServer().isEnabled()) {
            publishCrossServerTo(invite.inviterServer(), ACTION_TEAM_INVITE_DENIED, b -> b
                    .put("inviterUuid", invite.inviterUuid())
                    .put("targetName", player.getName()));
        }
    }

    private void handleLeave(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        TeamData team = cache.getTeamByPlayer(uuid);
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (team.isLeader(uuid)) {
            if (team.size() > 1) {
                send(player, "leader-must-transfer-or-disband");
                return;
            }
            // 仅剩队长一人时直接解散小队
            executeDisband(player, team);
            return;
        }

        repository.removeMemberAsync(team.teamId(), uuid).thenAccept(res -> {
            if (res.isOk() && res.team() != null) {
                TeamData updated = res.team();
                cache.putTeam(updated);
                broadcastTeamSync(updated);
                send(player, "left", updated.name());
                broadcastTeamNotification(updated, "member-left", player.getName());
            } else {
                sendCore(player, "common.internal-error");
            }
        });
    }

    private void handleKick(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (!team.isLeader(player.getUniqueId())) {
            send(player, "not-leader");
            return;
        }

        String targetInput = ctx.getRequired("player");
        resolveMemberInTeam(team, targetInput).thenAccept(opt -> {
            if (opt.isEmpty()) {
                send(player, "member-not-found", targetInput);
                return;
            }
            ResolvedMember target = opt.get();
            if (target.uuid().equals(player.getUniqueId())) {
                send(player, "cannot-kick-self");
                return;
            }
            repository.removeMemberAsync(team.teamId(), target.uuid()).thenAccept(res -> {
                if (!res.isOk() || res.team() == null) {
                    send(player, "member-not-found", target.name());
                    return;
                }
                TeamData updated = res.team();
                cache.putTeam(updated);
                broadcastTeamSync(updated);
                broadcastTeamNotification(updated, "kicked-notify-team", target.name());
                notifySpecificPlayer(target.uuid(), "kicked-notify-target", updated.name());
            });
        });
    }

    private void handlePromote(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (!team.isLeader(player.getUniqueId())) {
            send(player, "not-leader");
            return;
        }

        String targetInput = ctx.getRequired("player");
        resolveMemberInTeam(team, targetInput).thenAccept(opt -> {
            if (opt.isEmpty()) {
                send(player, "member-not-found", targetInput);
                return;
            }
            ResolvedMember target = opt.get();
            if (target.uuid().equals(player.getUniqueId())) {
                send(player, "cannot-promote-self");
                return;
            }
            repository.promoteLeaderAsync(team.teamId(), player.getUniqueId(), target.uuid()).thenAccept(res -> {
                if (!res.isOk() || res.team() == null) {
                    send(player, "member-not-found", target.name());
                    return;
                }
                TeamData updated = res.team();
                cache.putTeam(updated);
                broadcastTeamSync(updated);
                broadcastTeamNotification(updated, "promoted", updated.name(), player.getName(), target.name());
            });
        });
    }

    private void handleDisband(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (!team.isLeader(player.getUniqueId())) {
            send(player, "not-leader");
            return;
        }
        executeDisband(player, team);
    }

    private void executeDisband(@NotNull Player actor, @NotNull TeamData team) {
        repository.disbandTeamAsync(team.teamId(), actor.getUniqueId()).thenAccept(res -> {
            if (!res.isOk()) {
                send(actor, "not-leader");
                return;
            }
            TeamData removed = cache.removeTeam(team.teamId());
            TeamData snapshot = removed != null ? removed : team;

            notifyLocalTeamMembers(snapshot, "disbanded", snapshot.name(), actor.getName());
            if (crossServer().isEnabled()) {
                publishCrossServer(ACTION_TEAM_DISBAND, b -> b
                        .put("teamId", snapshot.teamId())
                        .put("teamName", snapshot.name())
                        .put("actorName", actor.getName()));
            }
        });
    }

    private void handleInfo(@NotNull CommandSender sender, @Nullable String teamNameOpt) {
        TeamData team;
        if (teamNameOpt != null && !teamNameOpt.isBlank()) {
            team = cache.getTeamByName(teamNameOpt);
            if (team == null) {
                send(sender, "team-not-found", teamNameOpt);
                return;
            }
        } else {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            team = cache.getTeamByPlayer(player.getUniqueId());
            if (team == null) {
                send(player, "not-in-team");
                return;
            }
        }

        // 异步解析成员名称并展示小队详情
        final TeamData targetTeam = team;
        List<TeamMember> members = new ArrayList<>(targetTeam.members().values());
        members.sort(Comparator.comparing((TeamMember m) -> m.role() == TeamRole.LEADER ? 0 : 1)
                .thenComparingLong(TeamMember::joinedAt));

        List<CompletableFuture<MemberDisplay>> futures = new ArrayList<>(members.size());
        for (TeamMember member : members) {
            futures.add(resolvePlayerName(member.playerUuid()).thenApply(name -> {
                Optional<NetworkPlayer> online = networkPlayers().findPlayer(member.playerUuid());
                return new MemberDisplay(member, name, online.map(NetworkPlayer::server).orElse(null));
            }));
        }

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).thenRun(() -> {
            List<MemberDisplay> resolved = futures.stream().map(CompletableFuture::join).toList();
            String leaderName = resolved.stream()
                    .filter(m -> m.member().playerUuid().equals(targetTeam.leaderUuid()))
                    .map(MemberDisplay::name)
                    .findFirst()
                    .orElse(targetTeam.leaderUuid().toString());

            sendPlain(sender, "info-header", targetTeam.name());
            Component ffTag = targetTeam.friendlyFire()
                    ? component(sender, "info-ff-on")
                    : component(sender, "info-ff-off");
            sendPlain(sender, "info-leader", leaderName, targetTeam.size(), maxTeamSize(), ffTag);
            sendPlain(sender, "info-members-header");
            for (MemberDisplay md : resolved) {
                Component roleTag = md.member().role() == TeamRole.LEADER
                        ? component(sender, "info-role-leader")
                        : component(sender, "info-role-member");
                Component statusTag = md.onlineServer() != null
                        ? component(sender, "info-online-tag", md.onlineServer())
                        : component(sender, "info-offline-tag");
                sendPlain(sender, "info-member-line", roleTag, md.name(), statusTag);
            }
        });
    }

    private void handleToggleFriendlyFire(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        if (!team.isLeader(player.getUniqueId())) {
            send(player, "not-leader");
            return;
        }
        boolean nextFf = !team.friendlyFire();
        repository.setFriendlyFireAsync(team.teamId(), player.getUniqueId(), nextFf).thenAccept(res -> {
            if (!res.isOk() || res.team() == null) {
                send(player, "not-leader");
                return;
            }
            TeamData updated = res.team();
            cache.putTeam(updated);
            broadcastTeamSync(updated);
            broadcastTeamNotification(updated, nextFf ? "ff-enabled" : "ff-disabled");
        });
    }

    private void handleTeamChat(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        TeamData team = cache.getTeamByPlayer(player.getUniqueId());
        if (team == null) {
            send(player, "not-in-team");
            return;
        }
        String rawMessage = ctx.getRequired("message");
        if (rawMessage.isBlank()) {
            sendCore(player, "common.invalid-args", "/tc <message>");
            return;
        }

        boolean allowColor = hasPermission(player, PERM_CHAT_COLOR);
        TeamRole role = team.roleOf(player.getUniqueId());
        String roleBadge = role == TeamRole.LEADER
                ? moduleConfig().getString("messages.role-badge-leader", "★")
                : moduleConfig().getString("messages.role-badge-member", "");
        String srcServer = serverId();

        deliverLocalTeamChat(team, roleBadge, player.getName(), srcServer, rawMessage, allowColor);
        if (crossServer().isEnabled()) {
            publishCrossServer(ACTION_TEAM_CHAT, b -> b
                    .put("teamId", team.teamId())
                    .put("teamName", team.name())
                    .put("roleBadge", roleBadge)
                    .put("senderName", player.getName())
                    .put("allowColor", allowColor)
                    .put("message", rawMessage));
        }
    }

    // =========================================================================
    // 跨服消息同步回调
    // =========================================================================

    private void onRemoteTeamSync(@NotNull CrossServerMessage msg) {
        JsonObject teamObj = msg.getObject("team");
        TeamData data = TeamData.fromJson(teamObj);
        if (data != null) {
            cache.putTeam(data);
        }
    }

    private void onRemoteTeamDisband(@NotNull CrossServerMessage msg) {
        UUID teamId = msg.getUuid("teamId");
        if (teamId == null) {
            return;
        }
        String teamName = msg.getString("teamName", "");
        String actorName = msg.getString("actorName", "");
        TeamData removed = cache.removeTeam(teamId);
        if (removed != null) {
            notifyLocalTeamMembers(removed, "disbanded", teamName.isEmpty() ? removed.name() : teamName, actorName);
        }
    }

    private void onRemoteTeamInvite(@NotNull CrossServerMessage msg) {
        UUID teamId = msg.getUuid("teamId");
        String teamName = msg.getString("teamName");
        UUID inviterUuid = msg.getUuid("inviterUuid");
        String inviterName = msg.getString("inviterName");
        String inviterServer = msg.getString("inviterServer", msg.sourceServer());
        UUID targetUuid = msg.getUuid("targetUuid");
        long createdAt = msg.getLong("createdAt", System.currentTimeMillis());
        long expiresAt = msg.getLong("expiresAt", createdAt + 60_000L);

        if (teamId == null || teamName == null || inviterUuid == null || inviterName == null || targetUuid == null) {
            return;
        }
        Player localTarget = Bukkit.getPlayer(targetUuid);
        if (localTarget == null || !localTarget.isOnline()) {
            return;
        }
        TeamInvite invite = new TeamInvite(teamId, teamName, inviterUuid, inviterName, inviterServer, targetUuid, createdAt, expiresAt);
        recordAndDeliverInvite(localTarget, invite);
    }

    private void onRemoteTeamInviteDenied(@NotNull CrossServerMessage msg) {
        UUID inviterUuid = msg.getUuid("inviterUuid");
        String targetName = msg.getString("targetName", "Unknown");
        if (inviterUuid == null) {
            return;
        }
        Player inviter = Bukkit.getPlayer(inviterUuid);
        if (inviter != null && inviter.isOnline()) {
            send(inviter, "invite-denied-notify", targetName);
        }
    }

    private void onRemoteTeamChat(@NotNull CrossServerMessage msg) {
        UUID teamId = msg.getUuid("teamId");
        if (teamId == null) {
            return;
        }
        TeamData team = cache.getTeamById(teamId);
        if (team == null) {
            return;
        }
        String roleBadge = msg.getString("roleBadge", "");
        String senderName = msg.getString("senderName", "Unknown");
        String rawMessage = msg.getString("message", "");
        boolean allowColor = msg.getBoolean("allowColor", false);
        deliverLocalTeamChat(team, roleBadge, senderName, msg.sourceServer(), rawMessage, allowColor);
    }

    private void onRemoteTeamNotify(@NotNull CrossServerMessage msg) {
        UUID targetPlayerUuid = msg.getUuid("targetPlayerUuid");
        String key = msg.getString("key");
        if (key == null || key.isBlank()) {
            return;
        }
        Object[] args = extractArgs(msg.payload().get("args"));

        if (targetPlayerUuid != null) {
            Player local = Bukkit.getPlayer(targetPlayerUuid);
            if (local != null && local.isOnline()) {
                send(local, key, args);
            }
            return;
        }

        UUID teamId = msg.getUuid("teamId");
        if (teamId == null) {
            return;
        }
        TeamData team = cache.getTeamById(teamId);
        if (team != null) {
            notifyLocalTeamMembers(team, key, args);
        }
    }

    // =========================================================================
    // 跨服发布与消息投递辅助
    // =========================================================================

    private void broadcastTeamSync(@NotNull TeamData team) {
        if (!crossServer().isEnabled()) {
            return;
        }
        publishCrossServer(ACTION_TEAM_SYNC, b -> b.put("team", team.toJson()));
    }

    private void broadcastTeamNotification(@NotNull TeamData team, @NotNull String messageKey, @NotNull Object... args) {
        notifyLocalTeamMembers(team, messageKey, args);
        if (crossServer().isEnabled()) {
            JsonArray arr = toJsonArgs(args);
            publishCrossServer(ACTION_TEAM_NOTIFY, b -> b
                    .put("teamId", team.teamId())
                    .put("key", messageKey)
                    .put("args", arr));
        }
    }

    private void notifySpecificPlayer(@NotNull UUID playerUuid, @NotNull String messageKey, @NotNull Object... args) {
        Player local = Bukkit.getPlayer(playerUuid);
        if (local != null && local.isOnline()) {
            send(local, messageKey, args);
            return;
        }
        if (crossServer().isEnabled()) {
            Optional<String> serverOpt = networkPlayers().getPlayerServer(playerUuid);
            serverOpt.ifPresent(targetServer -> publishCrossServerTo(targetServer, ACTION_TEAM_NOTIFY, b -> b
                    .put("targetPlayerUuid", playerUuid)
                    .put("key", messageKey)
                    .put("args", toJsonArgs(args))));
        }
    }

    private void notifyLocalTeamMembers(@NotNull TeamData team, @NotNull String messageKey, @NotNull Object... args) {
        for (UUID memberUuid : team.members().keySet()) {
            Player local = Bukkit.getPlayer(memberUuid);
            if (local != null && local.isOnline()) {
                send(local, messageKey, args);
            }
        }
    }

    private void deliverLocalTeamChat(
            @NotNull TeamData team,
            @NotNull String roleBadge,
            @NotNull String senderName,
            @NotNull String sourceServer,
            @NotNull String rawMessage,
            boolean allowColor
    ) {
        if (isMessageSilenced(null, "team-chat-format")) {
            return;
        }
        Component msgComp = allowColor ? AMPERSAND_LEGACY.deserialize(rawMessage) : Component.text(rawMessage);
        Component line = component("team-chat-format", team.name(), roleBadge, senderName, sourceServer, msgComp);
        for (UUID memberUuid : team.members().keySet()) {
            Player local = Bukkit.getPlayer(memberUuid);
            if (local != null && local.isOnline()) {
                coreMessages().sendComponent(local, line);
            }
        }
    }

    // =========================================================================
    // 邀请管理与名称解析辅助
    // =========================================================================

    private void recordAndDeliverInvite(@NotNull Player target, @NotNull TeamInvite invite) {
        pendingInvites.computeIfAbsent(target.getUniqueId(), k -> new ConcurrentHashMap<>())
                .put(invite.teamId(), invite);
        send(target, "invite-received", invite.inviterName(), invite.teamName());
    }

    @Nullable
    private TeamInvite findPendingInvite(@NotNull UUID targetUuid, @Nullable String teamNameOpt) {
        Map<UUID, TeamInvite> invites = pendingInvites.get(targetUuid);
        if (invites == null || invites.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        invites.entrySet().removeIf(e -> e.getValue().isExpired(now));
        if (invites.isEmpty()) {
            return null;
        }
        if (teamNameOpt != null && !teamNameOpt.isBlank()) {
            for (TeamInvite invite : invites.values()) {
                if (invite.teamName().equalsIgnoreCase(teamNameOpt)) {
                    return invite;
                }
            }
            return null;
        }
        // 未指定队名时取最新收到的有效邀请
        return invites.values().stream()
                .max(Comparator.comparingLong(TeamInvite::createdAt))
                .orElse(null);
    }

    private void removePendingInvite(@NotNull UUID targetUuid, @NotNull UUID teamId) {
        Map<UUID, TeamInvite> invites = pendingInvites.get(targetUuid);
        if (invites != null) {
            invites.remove(teamId);
            if (invites.isEmpty()) {
                pendingInvites.remove(targetUuid);
            }
        }
    }

    @NotNull
    private Optional<NetworkPlayer> resolveOnlineNetworkPlayer(@NotNull String name) {
        Player local = Bukkit.getPlayerExact(name);
        if (local != null && local.isOnline()) {
            return Optional.of(new NetworkPlayer(local.getUniqueId(), local.getName(), serverId(), System.currentTimeMillis()));
        }
        return networkPlayers().findPlayer(name);
    }

    @NotNull
    private CompletableFuture<Optional<ResolvedMember>> resolveMemberInTeam(@NotNull TeamData team, @NotNull String nameOrUuid) {
        try {
            UUID parsed = UUID.fromString(nameOrUuid);
            if (team.hasMember(parsed)) {
                return resolvePlayerName(parsed).thenApply(n -> Optional.of(new ResolvedMember(parsed, n)));
            }
        } catch (IllegalArgumentException ignored) {
        }

        // 先匹配在线/全网在线成员
        for (UUID memberUuid : team.members().keySet()) {
            Player local = Bukkit.getPlayer(memberUuid);
            if (local != null && local.getName().equalsIgnoreCase(nameOrUuid)) {
                return CompletableFuture.completedFuture(Optional.of(new ResolvedMember(memberUuid, local.getName())));
            }
            Optional<NetworkPlayer> np = networkPlayers().findPlayer(memberUuid);
            if (np.isPresent() && np.get().name().equalsIgnoreCase(nameOrUuid)) {
                return CompletableFuture.completedFuture(Optional.of(new ResolvedMember(memberUuid, np.get().name())));
            }
        }

        // 回退查玩家档案库（支持离线队员踢出/转让）
        return profiles().findByName(nameOrUuid).thenApply(opt -> opt
                .filter(p -> team.hasMember(p.uuid()))
                .map(p -> new ResolvedMember(p.uuid(), p.name())));
    }

    @NotNull
    private CompletableFuture<String> resolvePlayerName(@NotNull UUID uuid) {
        Player local = Bukkit.getPlayer(uuid);
        if (local != null) {
            return CompletableFuture.completedFuture(local.getName());
        }
        Optional<NetworkPlayer> np = networkPlayers().findPlayer(uuid);
        if (np.isPresent()) {
            return CompletableFuture.completedFuture(np.get().name());
        }
        return profiles().findByUuid(uuid)
                .thenApply(opt -> opt.map(PlayerProfile::name).orElse(uuid.toString()));
    }

    private int maxTeamSize() {
        return Math.max(2, moduleConfig().getInt("max-size", 6));
    }

    @NotNull
    private List<String> suggestNetworkPlayers(@NotNull CommandSender sender, @NotNull String current) {
        List<String> matched = new ArrayList<>(networkPlayers().matchOnlinePlayerNames(current));
        if (sender instanceof Player p) {
            matched.removeIf(n -> n.equalsIgnoreCase(p.getName()));
        }
        return matched;
    }

    @NotNull
    private List<String> suggestTeamMembers(@NotNull CommandSender sender, @NotNull String current) {
        if (!(sender instanceof Player p)) {
            return List.of();
        }
        TeamData team = cache.getTeamByPlayer(p.getUniqueId());
        if (team == null) {
            return List.of();
        }
        String lower = current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (UUID memberUuid : team.members().keySet()) {
            if (memberUuid.equals(p.getUniqueId())) {
                continue;
            }
            String name = networkPlayers().findPlayer(memberUuid)
                    .map(NetworkPlayer::name)
                    .or(() -> profiles().getCached(memberUuid).map(PlayerProfile::name))
                    .orElse(null);
            if (name != null && name.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(name);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @NotNull
    private List<String> suggestPendingInviteTeams(@NotNull CommandSender sender, @NotNull String current) {
        if (!(sender instanceof Player p)) {
            return List.of();
        }
        Map<UUID, TeamInvite> invites = pendingInvites.get(p.getUniqueId());
        if (invites == null || invites.isEmpty()) {
            return List.of();
        }
        long now = System.currentTimeMillis();
        String lower = current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (TeamInvite invite : invites.values()) {
            if (!invite.isExpired(now) && invite.teamName().toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(invite.teamName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @NotNull
    private List<String> suggestAllTeams(@NotNull String current) {
        String lower = current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String name : cache.allTeamNames()) {
            if (name.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(name);
            }
        }
        return out;
    }

    private static JsonArray toJsonArgs(Object[] args) {
        JsonArray arr = new JsonArray();
        for (Object arg : args) {
            arr.add(arg == null ? "" : String.valueOf(arg));
        }
        return arr;
    }

    private static Object[] extractArgs(@Nullable JsonElement el) {
        if (el == null || !el.isJsonArray()) {
            return new Object[0];
        }
        JsonArray arr = el.getAsJsonArray();
        Object[] out = new Object[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            out[i] = arr.get(i).isJsonNull() ? "" : arr.get(i).getAsString();
        }
        return out;
    }

    private record ResolvedMember(@NotNull UUID uuid, @NotNull String name) {
    }

    private record MemberDisplay(@NotNull TeamMember member, @NotNull String name, @Nullable String onlineServer) {
    }
}
