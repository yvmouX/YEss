package cn.yvmou.yess.module;

import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.module.announcement.AnnouncementConfig;
import cn.yvmou.yess.module.announcement.AnnouncementModule;
import cn.yvmou.yess.module.announcement.AnnouncementRotation;
import cn.yvmou.yess.module.chat.ChatConfig;
import cn.yvmou.yess.module.chat.ChatFilter;
import cn.yvmou.yess.module.chat.ChatFormatter;
import cn.yvmou.yess.module.chat.ChatModule;
import cn.yvmou.yess.module.privatemessage.PrivateMessageModule;
import cn.yvmou.yess.module.privatemessage.PrivateMessageRepository;
import cn.yvmou.yess.module.team.TeamData;
import cn.yvmou.yess.module.team.TeamFriendlyFireListener;
import cn.yvmou.yess.module.team.TeamModule;
import cn.yvmou.yess.module.team.TeamRepository;
import cn.yvmou.yess.module.team.TeamRole;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.InputStream;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 社交通信模块组（{@code chat}、{@code private-message}、{@code announcement}、{@code team}）综合测试。
 */
class SocialModulesTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryBus bus;
    private YEssPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        scheduler = TestScheduler.immediate();
        bus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(scheduler, null, bus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
    }

    @AfterEach
    void tearDown() {
        YEssPlugin.setTestOverrides(null);
        MockBukkit.unmock();
    }

    private void enableCrossServer() {
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.getConfig().set("cross-server.transport", "redis");
        plugin.saveConfig();
        plugin.reloadCore();
    }

    private static void drainMessages(PlayerMock player) {
        while (player.nextMessage() != null) {
            // 清空 MockBukkit 历史消息队列
        }
    }

    // =========================================================================
    // 1. 模块注册、默认关闭、零表污染、UTF-8 无 BOM 配置校验与热启停零泄漏
    // =========================================================================

    @Test
    void allFourSocialModulesDefaultDisabledAndConfigsUtf8NoBom() throws Exception {
        List<String> ids = List.of(ModuleIds.CHAT, ModuleIds.PRIVATE_MESSAGE, ModuleIds.ANNOUNCEMENT, ModuleIds.TEAM);
        for (String id : ids) {
            assertTrue(plugin.moduleManager().getModule(id).isPresent(), "Module registered: " + id);
            assertFalse(plugin.moduleManager().getModule(id).orElseThrow().isEnabled(), "Default disabled: " + id);

            // 检查 JAR 内默认配置存在且无 UTF-8 BOM
            try (InputStream in = plugin.getResource("modules/" + id + ".yml")) {
                assertNotNull(in, "Resource missing: modules/" + id + ".yml");
                byte[] bytes = in.readAllBytes();
                assertTrue(bytes.length > 0);
                assertFalse(bytes.length >= 3
                                && (bytes[0] & 0xFF) == 0xEF
                                && (bytes[1] & 0xFF) == 0xBB
                                && (bytes[2] & 0xFF) == 0xBF,
                        "BOM detected in modules/" + id + ".yml");
            }
        }

        // 未启用模块时绝不建模块业务表
        assertFalse(tableExists(plugin.storage().table(PrivateMessageRepository.TABLE_IGNORES)));
        assertFalse(tableExists(plugin.storage().table(TeamRepository.TABLE_TEAMS)));
        assertFalse(tableExists(plugin.storage().table(TeamRepository.TABLE_MEMBERS)));

        // 未启用时不注册任何命令或占位符
        assertFalse(plugin.ylib().getCommandManager().isRegistered("clearchat"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("msg"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("announce"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("team"));
        assertNull(plugin.placeholders().resolve(null, "msg_toggle"));
        assertNull(plugin.placeholders().resolve(null, "announce_enabled"));
        assertNull(plugin.placeholders().resolve(null, "team_name"));

        // 全部启用 -> 正常注册并按需建表；再全部停用 -> 零泄漏回收
        for (String id : ids) {
            assertTrue(plugin.enableModuleAndSave(id), "Enable failed: " + id);
        }
        assertTrue(tableExists(plugin.storage().table(PrivateMessageRepository.TABLE_IGNORES)));
        assertTrue(tableExists(plugin.storage().table(TeamRepository.TABLE_TEAMS)));
        assertTrue(tableExists(plugin.storage().table(TeamRepository.TABLE_MEMBERS)));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("clearchat"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("msg"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("broadcast"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("team"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("tc"));

        for (String id : ids) {
            assertTrue(plugin.disableModuleAndSave(id), "Disable failed: " + id);
        }
        assertFalse(plugin.ylib().getCommandManager().isRegistered("clearchat"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("msg"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("r"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("announce"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("broadcast"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("team"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("tc"));
        assertNull(plugin.placeholders().resolve(null, "msg_toggle"));
        assertNull(plugin.placeholders().resolve(null, "announce_enabled"));
        assertNull(plugin.placeholders().resolve(null, "team_name"));
    }

    // =========================================================================
    // 2. Chat 模块：敏感词过滤、防 MiniMessage 注入、@提醒、冷却、清屏与跨服公屏
    // =========================================================================

    @Test
    void chatFilterReplaceBlockAndRegex() {
        ChatConfig.FilterSettings replaceSettings = new ChatConfig.FilterSettings(
                true, ChatConfig.FilterMode.REPLACE, "*", true, true,
                List.of("badword", "傻逼", "regex:https?://\\S+")
        );
        ChatFilter replaceFilter = new ChatFilter(replaceSettings);

        ChatFilter.FilterResult r1 = replaceFilter.filter("Hello BADWORD and 傻逼 visit https://evil.test now");
        assertTrue(r1.matched());
        assertFalse(r1.blocked());
        assertEquals("Hello ******* and ** visit ***************** now", r1.output());

        ChatFilter.FilterResult clean = replaceFilter.filter("文明发言你好世界");
        assertFalse(clean.matched());
        assertFalse(clean.blocked());
        assertEquals("文明发言你好世界", clean.output());

        ChatConfig.FilterSettings blockSettings = new ChatConfig.FilterSettings(
                true, ChatConfig.FilterMode.BLOCK, "*", true, true, List.of("nmsl")
        );
        ChatFilter blockFilter = new ChatFilter(blockSettings);
        ChatFilter.FilterResult blocked = blockFilter.filter("you NMSL!");
        assertTrue(blocked.matched());
        assertTrue(blocked.blocked());
    }

    @Test
    void chatFormatterPreventsMiniMessageAndPapiInjectionAndHighlightsMentions() {
        // 1. 无权限：&a 与 <red> 与 <click> 全部按纯文本保留
        Component plainUser = ChatFormatter.formatPlayerMessage("&aHi <red><click:run_command:'/op me'>evil</click>", false, false);
        assertEquals("&aHi <red><click:run_command:'/op me'>evil</click>", PLAIN.serialize(plainUser));
        assertNull(plainUser.color());

        // 2. 仅 yess.chat.color：解析 &a，但绝不解析 <red> / <click> 防止标签注入
        Component colorUser = ChatFormatter.formatPlayerMessage("&aHi <red><click:run_command:'/op me'>evil</click>", true, false);
        String colorPlain = PLAIN.serialize(colorUser);
        assertTrue(colorPlain.contains("<red><click:run_command:'/op me'>evil</click>"));
        assertFalse(hasAnyClickEvent(colorUser), "Color permission must never allow click tag injection");

        // 3. yess.chat.minimessage：允许颜色标签，但阻断危险 <click> 标签
        Component miniUser = ChatFormatter.formatPlayerMessage("<red>Hello</red> <click:run_command:'/op me'>hack</click>", false, true);
        assertFalse(hasAnyClickEvent(miniUser), "Player MiniMessage must block dangerous click tags");
        assertTrue(PLAIN.serialize(miniUser).contains("Hello"));

        // 4. 模板渲染：解析模板内 %yess_server_id%，但玩家消息中的 %yess_server_id% 和 <red> 绝不二次展开
        Component playerMsg = ChatFormatter.formatPlayerMessage("<red>%yess_server_id%", false, false);
        Component full = ChatFormatter.renderChatTemplate(
                "[%yess_server_id%] {player}: {message}",
                null,
                plugin.placeholders(),
                "survival-1",
                "生存一区",
                "Alice",
                Component.text("Alice"),
                "world",
                playerMsg
        );
        assertEquals("[survival-1] Alice: <red>%yess_server_id%", PLAIN.serialize(full));

        // 5. @玩家提醒：长名优先匹配 @Alex123，过滤自身，高亮文本
        UUID senderId = UUID.randomUUID();
        UUID alexId = UUID.randomUUID();
        UUID alex123Id = UUID.randomUUID();
        ChatConfig.MentionSettings mentionSettings = new ChatConfig.MentionSettings(
                true, "@", "<yellow>@{name}</yellow>", "", 1.0f, 1.0f, true, false, false
        );
        List<ChatFormatter.MentionCandidate> candidates = List.of(
                new ChatFormatter.MentionCandidate(senderId, "Sender", "survival-1"),
                new ChatFormatter.MentionCandidate(alexId, "Alex", "survival-1"),
                new ChatFormatter.MentionCandidate(alex123Id, "Alex123", "survival-2")
        );
        ChatFormatter.MentionResult mRes = ChatFormatter.applyMentions(
                Component.text("hi @Alex123 and @Sender"),
                "hi @Alex123 and @Sender",
                candidates,
                senderId,
                mentionSettings
        );
        assertEquals(1, mRes.mentioned().size());
        assertEquals(alex123Id, mRes.mentioned().get(0).uuid());
    }

    @Test
    void chatModuleEventFilterCooldownCrossServerAndClearChat() {
        enableCrossServer();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.CHAT));
        ChatModule chat = (ChatModule) plugin.moduleManager().getModule(ModuleIds.CHAT).orElseThrow();

        PlayerMock alice = server.addPlayer("Alice");
        PlayerMock bob = server.addPlayer("Bob");
        alice.setOp(false);
        bob.setOp(false);

        // 模拟 AsyncChatEvent：敏感词替换 + 格式化 + 跨服广播
        AsyncChatEvent chatEvent = new AsyncChatEvent(
                true,
                alice,
                new HashSet<>(List.of(alice, bob)),
                ChatRenderer.defaultRenderer(),
                Component.text("你好 nmsl @Bob <red>inject"),
                Component.text("你好 nmsl @Bob <red>inject"),
                null
        );
        chat.onAsyncChat(chatEvent);
        assertFalse(chatEvent.isCancelled());
        String filteredMsg = PLAIN.serialize(chatEvent.message());
        assertTrue(filteredMsg.contains("****"), "Sensitive word should be masked: " + filteredMsg);
        assertTrue(filteredMsg.contains("<red>inject"), "MiniMessage tag must not be parsed without perm");
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.CHAT)).stream()
                .anyMatch(m -> m.action().equals(ChatModule.ACTION_CHAT)), "Cross-server chat should publish");

        // 紧接着第二次发言应触发冷却拦截
        AsyncChatEvent spamEvent = new AsyncChatEvent(
                true, alice, new HashSet<>(List.of(alice)),
                ChatRenderer.defaultRenderer(),
                Component.text("spam"), Component.text("spam"), null
        );
        chat.onAsyncChat(spamEvent);
        assertTrue(spamEvent.isCancelled(), "Second immediate message must be blocked by cooldown");

        // /clearchat -g 应发布跨服 clear_chat
        alice.setOp(true);
        bus.clearPublished();
        assertTrue(alice.performCommand("clearchat -g"));
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.CHAT)).stream()
                .anyMatch(m -> m.action().equals(ChatModule.ACTION_CLEAR_CHAT)));
    }

    // =========================================================================
    // 3. Private-Message 模块：SQLite 屏蔽表 CRUD、本地与跨服 /msg /r /msgtoggle /socialspy
    // =========================================================================

    @Test
    void privateMessageIgnoreRepositoryCrudAndLocalCrossServerMessaging() throws Exception {
        enableCrossServer();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PRIVATE_MESSAGE));
        PrivateMessageModule pm = (PrivateMessageModule) plugin.moduleManager().getModule(ModuleIds.PRIVATE_MESSAGE).orElseThrow();

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        PrivateMessageRepository repo = pm.repository();

        // SQLite ignores 表 CRUD 验证
        assertFalse(repo.isIgnoring(u1, u2));
        assertTrue(repo.addIgnore(u1, u2, System.currentTimeMillis()));
        assertFalse(repo.addIgnore(u1, u2, System.currentTimeMillis()), "Duplicate insert should be ignored");
        assertTrue(repo.isIgnoring(u1, u2));
        assertEquals(Set.of(u2), repo.listIgnored(u1));
        assertFalse(repo.toggleIgnore(u1, u2, System.currentTimeMillis()), "Toggle existing should remove");
        assertFalse(repo.isIgnoring(u1, u2));
        assertTrue(repo.toggleIgnore(u1, u2, System.currentTimeMillis()), "Toggle absent should add");
        assertTrue(repo.removeIgnore(u1, u2));
        assertTrue(repo.listIgnored(u1).isEmpty());

        // 本地玩家与管理员
        PlayerMock alice = server.addPlayer("Alice");
        PlayerMock bob = server.addPlayer("Bob");
        PlayerMock admin = server.addPlayer("AdminSpy");
        alice.setOp(false);
        bob.setOp(false);
        admin.setOp(true);

        // 开启 SocialSpy
        assertTrue(admin.performCommand("socialspy"));
        assertTrue(pm.isSocialSpyEnabled(admin.getUniqueId()));
        admin.nextMessage();

        // /msg 带空格内容 + /r 回复
        assertTrue(alice.performCommand("msg Bob hello world from alice"));
        assertNotNull(pm.getLastReplyTarget(alice.getUniqueId()));
        assertEquals(bob.getUniqueId(), pm.getLastReplyTarget(alice.getUniqueId()).uuid());
        assertEquals(alice.getUniqueId(), pm.getLastReplyTarget(bob.getUniqueId()).uuid());
        String spyMsg = admin.nextMessage();
        assertNotNull(spyMsg, "SocialSpy should receive PM copy");
        assertTrue(spyMsg.contains("hello world from alice"));

        // /r 快捷回复
        assertTrue(bob.performCommand("r got it thanks"));
        String spyReply = admin.nextMessage();
        assertNotNull(spyReply);
        assertTrue(spyReply.contains("got it thanks"));

        // /msgtoggle 切换与 PAPI %yess_msg_toggle%
        assertEquals("off", plugin.placeholders().resolve(bob, "msg_toggle"));
        assertTrue(bob.performCommand("msgtoggle"));
        assertEquals("on", plugin.placeholders().resolve(bob, "msg_toggle"));
        assertTrue(pm.isMsgToggled(bob.getUniqueId()));

        // 开启拒收后普通玩家私聊被拦截，管理（bypass-ignore）仍可发送
        drainMessages(alice);
        drainMessages(bob);
        assertTrue(alice.performCommand("msg Bob blocked message"));
        assertNull(bob.nextMessage(), "Toggled-on player should not receive PM from regular player");

        // 关闭 msgtoggle，改测 /ignore 屏蔽
        assertTrue(bob.performCommand("msgtoggle"));
        assertEquals("off", plugin.placeholders().resolve(bob, "msg_toggle"));
        assertTrue(bob.performCommand("ignore Alice"));
        assertTrue(repo.isIgnoring(bob.getUniqueId(), alice.getUniqueId()));
        drainMessages(bob);
        assertTrue(alice.performCommand("msg Bob ignored message"));
        assertNull(bob.nextMessage(), "Ignored sender should not deliver PM");

        // 跨服私聊：模拟远端服 survival-2 在线玩家 Charlie
        UUID charlieId = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", charlieId)
                .put("name", "Charlie")
                .put("server", "survival-2")
                .build();
        bus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        bus.clearPublished();
        assertTrue(alice.performCommand("msg Charlie cross server hello"));
        List<CrossServerMessage> sent = bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.PRIVATE_MESSAGE));
        assertTrue(sent.stream().anyMatch(m -> m.action().equals(PrivateMessageModule.ACTION_PM_SEND)
                && "survival-2".equals(m.targetServer())
                && "cross server hello".equals(m.getString("message"))));

        // 模拟远端回执 OK -> 同步 Alice 的跨服 /r 目标
        CrossServerMessage okResult = CrossServerMessage.builder("survival-2", ModuleIds.PRIVATE_MESSAGE, PrivateMessageModule.ACTION_PM_RESULT)
                .targetServer("survival-1")
                .put("status", "OK")
                .put("senderUuid", alice.getUniqueId())
                .put("targetUuid", charlieId)
                .put("targetName", "Charlie")
                .put("targetServer", "survival-2")
                .put("message", "cross server hello")
                .build();
        bus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.PRIVATE_MESSAGE), "survival-2", okResult.toJson());
        assertEquals(charlieId, pm.getLastReplyTarget(alice.getUniqueId()).uuid());

        // /r 跨服快捷回复应继续定向发往 survival-2
        bus.clearPublished();
        assertTrue(alice.performCommand("r second cross msg"));
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.PRIVATE_MESSAGE)).stream()
                .anyMatch(m -> m.action().equals(PrivateMessageModule.ACTION_PM_SEND)
                        && "survival-2".equals(m.targetServer())
                        && "second cross msg".equals(m.getString("message"))));
    }

    // =========================================================================
    // 4. Announcement 模块：轮播/随机索引、4 独立子开关、免打扰与跨服广播
    // =========================================================================

    @Test
    void announcementRotationSubTogglesAndCrossServerBroadcast() {
        enableCrossServer();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.ANNOUNCEMENT));
        AnnouncementModule ann = (AnnouncementModule) plugin.moduleManager().getModule(ModuleIds.ANNOUNCEMENT).orElseThrow();

        // 默认 event-messages 子开关必须为 false
        assertFalse(ann.announcementConfig().eventMessages().enabled());
        assertTrue(ann.announcementConfig().scheduler().enabled());
        assertTrue(ann.announcementConfig().broadcast().enabled());
        assertTrue(ann.announcementConfig().welcome().enabled());

        // 验证顺序轮播索引循环
        List<AnnouncementConfig.AnnouncementEntry> entries = ann.announcementConfig().scheduler().entries();
        assertTrue(entries.size() >= 3);
        AnnouncementRotation seq = new AnnouncementRotation(entries, AnnouncementConfig.RotationMode.SEQUENTIAL);
        for (int cycle = 0; cycle < 2; cycle++) {
            for (int expected = 0; expected < entries.size(); expected++) {
                assertEquals(expected, seq.nextIndex());
            }
        }
        assertTrue(seq.getByOneBasedIndex(1).isPresent());
        assertTrue(seq.getByOneBasedIndex(0).isEmpty());
        assertTrue(seq.getByOneBasedIndex(entries.size() + 1).isEmpty());

        // 验证随机模式绝不连续两次抽到同一条
        AnnouncementRotation rnd = new AnnouncementRotation(entries, AnnouncementConfig.RotationMode.RANDOM, new Random(42L));
        int prev = -1;
        for (int i = 0; i < 30; i++) {
            int cur = rnd.nextIndex();
            assertTrue(cur >= 0 && cur < entries.size());
            if (prev != -1) {
                assertFalse(cur == prev, "Random rotation should avoid immediate repeat");
            }
            prev = cur;
        }

        // /announce toggle 与 PAPI %yess_announce_enabled%
        PlayerMock player = server.addPlayer("Viewer");
        player.setOp(false);
        assertEquals("on", plugin.placeholders().resolve(player, "announce_enabled"));
        assertTrue(player.performCommand("announce toggle"));
        assertEquals("off", plugin.placeholders().resolve(player, "announce_enabled"));
        assertFalse(ann.isPlayerAnnounceEnabled(player.getUniqueId()));

        // 管理员 /broadcast（跨服）与 /broadcast -l（仅本服）
        PlayerMock admin = server.addPlayer("Admin");
        admin.setOp(true);
        bus.clearPublished();
        assertTrue(admin.performCommand("broadcast 全服维护通知 10 分钟后重启"));
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.ANNOUNCEMENT)).stream()
                .anyMatch(m -> m.action().equals(AnnouncementModule.ACTION_BROADCAST)
                        && "全服维护通知 10 分钟后重启".equals(m.getString("message"))));

        bus.clearPublished();
        assertTrue(admin.performCommand("broadcast -l 仅本服公告"));
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.ANNOUNCEMENT)).isEmpty(),
                "-l broadcast must stay local");

        // 动态关闭 broadcast 与 welcome 子开关并重载 -> 命令自动卸载，scheduler 保留
        ann.moduleConfig().set("broadcast.enabled", false);
        ann.moduleConfig().set("welcome.enabled", false);
        ann.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.ANNOUNCEMENT));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("broadcast"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("motd"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("rules"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("announce"));
    }

    // =========================================================================
    // 5. Team 模块：UUID 表迁移与数据一致性、队长转让、解散、跨服同步、PAPI 与全向免伤
    // =========================================================================

    @Test
    void teamRepositoryLifecyclePromoteDisbandAndCacheConsistency() throws Exception {
        enableCrossServer();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TEAM));
        TeamModule teamMod = (TeamModule) plugin.moduleManager().getModule(ModuleIds.TEAM).orElseThrow();
        TeamRepository repo = teamMod.repository();

        UUID leaderId = UUID.randomUUID();
        UUID memberA = UUID.randomUUID();
        UUID memberB = UUID.randomUUID();

        // 1. 创建小队（独立 UUID team_id，不以名字做主键）
        TeamRepository.OpResult created = repo.createTeam("Phoenix", leaderId, false, 1000L);
        assertTrue(created.isOk());
        assertNotNull(created.team());
        UUID teamId = created.team().teamId();
        assertEquals(leaderId, created.team().leaderUuid());
        assertEquals(TeamRole.LEADER, created.team().roleOf(leaderId));
        assertFalse(created.team().friendlyFire());

        // 同名（不区分大小写）拒绝
        assertEquals(TeamRepository.OpStatus.NAME_TAKEN,
                repo.createTeam("phoenix", memberA, false, 1001L).status());
        // 已在队中拒绝再建
        assertEquals(TeamRepository.OpStatus.ALREADY_IN_TEAM,
                repo.createTeam("Another", leaderId, false, 1002L).status());

        // 2. 加入成员并验证人数上限与单人单队约束
        TeamRepository.OpResult addedA = repo.addMember(teamId, memberA, 2, 1003L);
        assertTrue(addedA.isOk());
        assertEquals(2, addedA.team().size());
        assertEquals(TeamRepository.OpStatus.TEAM_FULL,
                repo.addMember(teamId, memberB, 2, 1004L).status());
        assertTrue(repo.addMember(teamId, memberB, 6, 1005L).isOk());
        assertEquals(TeamRepository.OpStatus.ALREADY_IN_TEAM,
                repo.addMember(teamId, memberA, 6, 1006L).status());

        // 3. 队长转让：原子更新 teams.leader_uuid 及 team_members.role
        TeamRepository.OpResult promoted = repo.promoteLeader(teamId, leaderId, memberA);
        assertTrue(promoted.isOk());
        TeamData afterPromote = promoted.team();
        assertNotNull(afterPromote);
        assertEquals(memberA, afterPromote.leaderUuid());
        assertEquals(TeamRole.LEADER, afterPromote.roleOf(memberA));
        assertEquals(TeamRole.MEMBER, afterPromote.roleOf(leaderId));
        assertEquals(TeamRole.MEMBER, afterPromote.roleOf(memberB));

        // 验证落库重新读取一致
        Optional<TeamData> reloaded = repo.loadTeam(teamId);
        assertTrue(reloaded.isPresent());
        assertEquals(memberA, reloaded.get().leaderUuid());
        assertEquals(TeamRole.LEADER, reloaded.get().roleOf(memberA));
        assertEquals(TeamRole.MEMBER, reloaded.get().roleOf(leaderId));

        // 老队长再操作应被拒绝 NOT_LEADER
        assertEquals(TeamRepository.OpStatus.NOT_LEADER,
                repo.setFriendlyFire(teamId, leaderId, true).status());
        // 新队长切换友伤成功
        TeamRepository.OpResult ffRes = repo.setFriendlyFire(teamId, memberA, true);
        assertTrue(ffRes.isOk());
        assertTrue(ffRes.team().friendlyFire());

        // 4. 解散小队：彻底删除 teams 与 team_members 行，原成员可立即重新建队
        TeamRepository.OpResult disbanded = repo.disbandTeam(teamId, memberA);
        assertTrue(disbanded.isOk());
        assertTrue(repo.loadTeam(teamId).isEmpty());
        assertTrue(repo.loadTeamByPlayer(leaderId).isEmpty());
        assertTrue(repo.loadTeamByPlayer(memberA).isEmpty());
        assertTrue(repo.loadTeamByPlayer(memberB).isEmpty());
        assertTrue(repo.createTeam("Phoenix", memberB, false, 2000L).isOk(), "Name & players freed after disband");
    }

    @Test
    void teamCommandsCrossServerChatPapiAndOmnidirectionalFriendlyFire() {
        enableCrossServer();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TEAM));
        TeamModule teamMod = (TeamModule) plugin.moduleManager().getModule(ModuleIds.TEAM).orElseThrow();

        PlayerMock leader = server.addPlayer("Leader");
        PlayerMock member1 = server.addPlayer("MemberOne");
        PlayerMock member2 = server.addPlayer("MemberTwo");
        PlayerMock outsider = server.addPlayer("Outsider");
        leader.setOp(false);
        member1.setOp(false);
        member2.setOp(false);
        outsider.setOp(false);

        // /team create + PAPI
        assertTrue(leader.performCommand("team create Alpha"));
        assertEquals("Alpha", plugin.placeholders().resolve(leader, "team_name"));
        assertEquals("LEADER", plugin.placeholders().resolve(leader, "team_role"));
        assertEquals("1", plugin.placeholders().resolve(leader, "team_size"));

        // /team invite + accept（含可点击按钮校验）
        member1.nextComponentMessage(); // clear any join msg
        assertTrue(leader.performCommand("team invite MemberOne"));
        Component inviteComp = member1.nextComponentMessage();
        assertNotNull(inviteComp);
        assertTrue(hasAnyClickEvent(inviteComp), "Team invite must contain clickable accept/deny buttons");
        assertTrue(member1.performCommand("team accept"));

        assertTrue(leader.performCommand("team invite MemberTwo"));
        assertTrue(member2.performCommand("team accept Alpha"));

        assertEquals("3", plugin.placeholders().resolve(leader, "team_size"));
        assertEquals("Alpha", plugin.placeholders().resolve(member1, "team_name"));
        assertEquals("MEMBER", plugin.placeholders().resolve(member1, "team_role"));

        // 全向队内免伤（friendly_fire = false）
        TeamFriendlyFireListener ff = teamMod.friendlyFireListener();
        // 队长 -> 队员
        assertTrue(fireDamage(ff, leader, member1).isCancelled());
        // 队员 -> 队长
        assertTrue(fireDamage(ff, member1, leader).isCancelled());
        // 队员1 -> 队员2
        assertTrue(fireDamage(ff, member1, member2).isCancelled());
        // 自己伤害自己不拦截
        assertFalse(fireDamage(ff, leader, leader).isCancelled());
        // 对非队友不拦截
        assertFalse(fireDamage(ff, leader, outsider).isCancelled());

        // 间接伤害归属：箭矢 / 滞留药水云 / TNT / 驯服宠物
        Arrow arrow = Mockito.mock(Arrow.class);
        Mockito.when(arrow.getShooter()).thenReturn(member1);
        assertSame(member1, TeamFriendlyFireListener.resolveAttacker(arrow, true));
        assertTrue(fireDamage(ff, arrow, member2).isCancelled());

        AreaEffectCloud cloud = Mockito.mock(AreaEffectCloud.class);
        Mockito.when(cloud.getSource()).thenReturn(leader);
        assertSame(leader, TeamFriendlyFireListener.resolveAttacker(cloud, true));
        assertTrue(fireDamage(ff, cloud, member1).isCancelled());

        TNTPrimed tnt = Mockito.mock(TNTPrimed.class);
        Mockito.when(tnt.getSource()).thenReturn(member2);
        assertSame(member2, TeamFriendlyFireListener.resolveAttacker(tnt, true));
        assertTrue(fireDamage(ff, tnt, leader).isCancelled());

        Wolf pet = Mockito.mock(Wolf.class);
        Mockito.when(pet.isTamed()).thenReturn(true);
        Mockito.when(pet.getOwner()).thenReturn(leader);
        assertSame(leader, TeamFriendlyFireListener.resolveAttacker(pet, true));
        assertTrue(fireDamage(ff, pet, member2).isCancelled());

        // 开启队内友伤 (/team ff) 后应放行伤害
        assertTrue(leader.performCommand("team ff"));
        assertFalse(fireDamage(ff, member1, member2).isCancelled());

        // 跨服小队聊天 /tc 发布跨服消息
        bus.clearPublished();
        assertTrue(member1.performCommand("tc 集合打龙！"));
        assertTrue(bus.publishedFor(CrossServerService.busChannelForModule(ModuleIds.TEAM)).stream()
                .anyMatch(m -> m.action().equals(TeamModule.ACTION_TEAM_CHAT)
                        && "集合打龙！".equals(m.getString("message"))));

        // /team promote 转移队长并同步全部成员缓存与 PAPI
        assertTrue(leader.performCommand("team promote MemberOne"));
        assertEquals("MEMBER", plugin.placeholders().resolve(leader, "team_role"));
        assertEquals("LEADER", plugin.placeholders().resolve(member1, "team_role"));
        assertEquals(member1.getUniqueId(), teamMod.cache().getTeamByName("Alpha").leaderUuid());

        // 新队长解散小队 -> 所有成员缓存与 PAPI 归零
        assertTrue(member1.performCommand("team disband"));
        assertEquals("", plugin.placeholders().resolve(leader, "team_name"));
        assertEquals("0", plugin.placeholders().resolve(member1, "team_size"));
        assertNull(teamMod.cache().getTeamByPlayer(member2.getUniqueId()));
    }

    // =========================================================================
    // 辅助工具
    // =========================================================================

    @SuppressWarnings("deprecation")
    private static EntityDamageByEntityEvent fireDamage(TeamFriendlyFireListener listener, Entity damager, Player victim) {
        EntityDamageByEntityEvent event = new EntityDamageByEntityEvent(
                damager, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 4.0
        );
        listener.onEntityDamageByEntity(event);
        return event;
    }

    private boolean tableExists(String tableName) throws Exception {
        return plugin.storage().database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT name FROM sqlite_master WHERE type='table' AND name=?")) {
                ps.setString(1, tableName);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    private static boolean hasAnyClickEvent(Component component) {
        if (component == null) {
            return false;
        }
        if (component.clickEvent() != null && component.clickEvent().action() == ClickEvent.Action.RUN_COMMAND) {
            return true;
        }
        for (Component child : component.children()) {
            if (hasAnyClickEvent(child)) {
                return true;
            }
        }
        return false;
    }

    private static final class InMemoryBus implements CrossServerBus {
        private final String serverId;
        private final Map<String, List<Consumer<BusMessage>>> listeners = new ConcurrentHashMap<>();
        private final List<BusMessage> published = new CopyOnWriteArrayList<>();
        private final AtomicBoolean running = new AtomicBoolean(false);

        InMemoryBus(String serverId) {
            this.serverId = serverId;
        }

        void deliverFromRemote(String channel, String sourceServer, String payload) {
            BusMessage msg = new BusMessage(channel, sourceServer, payload, System.currentTimeMillis());
            List<Consumer<BusMessage>> list = listeners.get(channel);
            if (list != null) {
                for (Consumer<BusMessage> c : list) {
                    c.accept(msg);
                }
            }
        }

        List<CrossServerMessage> publishedFor(String channel) {
            List<CrossServerMessage> out = new ArrayList<>();
            for (BusMessage raw : published) {
                if (channel.equals(raw.getChannel())) {
                    out.add(CrossServerMessage.fromJson(raw.getPayload()));
                }
            }
            return out;
        }

        void clearPublished() {
            published.clear();
        }

        @Override
        public @NotNull CrossServerMode getMode() {
            return CrossServerMode.REDIS;
        }

        @Override
        public @NotNull String getServerId() {
            return serverId;
        }

        @Override
        public @NotNull String describe() {
            return "InMemoryBus(" + serverId + ")";
        }

        @Override
        public void start() {
            running.set(true);
        }

        @Override
        public boolean isRunning() {
            return running.get();
        }

        @Override
        public void publish(@NotNull String channel, @NotNull String payload) {
            published.add(new BusMessage(channel, serverId, payload, System.currentTimeMillis()));
        }

        @Override
        public @NotNull BusSubscription subscribe(@NotNull String channel, @NotNull Consumer<BusMessage> listener) {
            listeners.computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>()).add(listener);
            AtomicBoolean active = new AtomicBoolean(true);
            return new BusSubscription() {
                @Override
                public @NotNull String getChannel() {
                    return channel;
                }

                @Override
                public boolean isActive() {
                    return active.get();
                }

                @Override
                public void unsubscribe() {
                    if (active.compareAndSet(true, false)) {
                        List<Consumer<BusMessage>> list = listeners.get(channel);
                        if (list != null) {
                            list.remove(listener);
                        }
                    }
                }

                @Override
                public void close() {
                    unsubscribe();
                }
            };
        }

        @Override
        public @NotNull BusSubscription subscribeAll(@NotNull Consumer<BusMessage> listener) {
            return subscribe("*", listener);
        }

        @Override
        public void close() {
            running.set(false);
            listeners.clear();
            published.clear();
        }
    }
}
