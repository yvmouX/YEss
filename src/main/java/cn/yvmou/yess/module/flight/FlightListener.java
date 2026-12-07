package cn.yvmou.yess.module.flight;

import cn.yvmou.yess.module.team.TeamFriendlyFireListener;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * {@code flight} 模块统一事件监听器（通过 {@code ModuleContext} 注册，模块停用自动注销零泄漏）。
 * <p>
 * 覆盖：入服加载、离服立刻落盘同步、切世界 1 tick 延迟兼容检查、游戏模式切换、
 * 起飞校验、PvP/PvE 受击中断与冷却、高空断电一次性免摔伤保护、以及右键充能道具交互。
 * </p>
 */
final class FlightListener implements Listener {

    private final FlightModule module;

    FlightListener(@NotNull FlightModule module) {
        this.module = Objects.requireNonNull(module, "module must not be null");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        module.handlePlayerJoin(event.getPlayer());
    }

    // HIGH 优先级早于核心退出清理，确保立即持久化并同步最新余额
    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerQuit(PlayerQuitEvent event) {
        module.handlePlayerQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        module.handlePlayerChangedWorld(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        module.handleGameModeChange(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        module.handleToggleFlightEvent(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        if (event.getDamage() <= 0.0) {
            return;
        }
        FlightConfig.CombatSettings combat = module.config().combat();
        if (!combat.cancelOnPvp() && !combat.cancelOnPve()) {
            return;
        }
        Entity damager = event.getDamager();
        Player attacker = TeamFriendlyFireListener.resolveAttacker(damager, combat.includeTamedPets());
        if (attacker != null) {
            if (attacker.getUniqueId().equals(victim.getUniqueId())) {
                return;
            }
            if (combat.cancelOnPvp()) {
                module.handleCombatHitOnEntityThread(victim, true);
            }
            return;
        }
        if (combat.cancelOnPve() && damager != null) {
            module.handleCombatHitOnEntityThread(victim, false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFallDamage(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FALL) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (module.consumeFallProtectionOnFallDamage(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.useItemInHand() == Event.Result.DENY) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        if (!module.isSurvivalOrAdventureMode(player.getGameMode())) {
            return;
        }
        // 未潜行右键箱子/门/工作台等可交互方块时优先放行原版交互，防止误烧高价值充能水晶
        if (action == Action.RIGHT_CLICK_BLOCK && !player.isSneaking()) {
            Block clicked = event.getClickedBlock();
            if (clicked != null && clicked.getType().isInteractable()) {
                return;
            }
        }
        FlightConfig cfg = module.config();
        if (!cfg.features().itemCharge() || !cfg.itemCharge().allowRightClick()) {
            return;
        }
        ItemStack hand = event.getItem();
        if (hand == null || hand.getType().isAir()) {
            return;
        }
        FlightConfig.ChargeItemRule rule = module.matchChargeItem(hand);
        if (rule == null) {
            return;
        }
        if (cfg.itemCharge().rightClickOnlyCustomOrSneak() && !rule.isCustomItemRule() && !player.isSneaking()) {
            return;
        }
        if (!module.canUseItemCharge(player)) {
            return;
        }
        // 命中合法充能道具交互：始终取消默认右键行为（防放置方块或原版消耗），并在冷却外执行充能
        event.setCancelled(true);
        if (!module.tryAcquireRightClickChargeSlot(player.getUniqueId())) {
            return;
        }
        module.chargeFromMainHandOnEntityThread(player, false);
    }
}
