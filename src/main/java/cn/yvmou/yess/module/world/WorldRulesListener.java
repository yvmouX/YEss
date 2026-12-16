package cn.yvmou.yess.module.world;

import cn.yvmou.yess.module.team.TeamFriendlyFireListener;
import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.projectiles.ProjectileSource;
import org.jetbrains.annotations.NotNull;

import java.util.Iterator;
import java.util.Objects;
import java.util.Set;

/**
 * {@code world} 模块统一事件监听器（通过 {@code ModuleContext} 注册，模块停用零泄漏）。
 * <p>
 * 覆盖：
 * <ul>
 *     <li>上次位置精准捕获：{@link PlayerTeleportEvent}（MONITOR 捕获离开前的 {@code event.getFrom()}，绝不在 {@link PlayerChangedWorldEvent} 误存新世界坐标）与 {@link PlayerQuitEvent}</li>
 *     <li>进出世界动作链与规则：准入权限拦截、强制游戏模式、禁飞、禁鞘翅、禁用命令、禁 PvP（含投射物/药水/TNT/宠物）、禁伤害、禁饥饿</li>
 *     <li>世界选择 GUI 点击/拖拽保护与翻页/左右键传送交互</li>
 * </ul>
 * </p>
 */
final class WorldRulesListener implements Listener {

    private static final Set<PotionEffectType> HARMFUL_POTION_EFFECTS = Set.of(
            PotionEffectType.POISON,
            PotionEffectType.WITHER,
            PotionEffectType.INSTANT_DAMAGE,
            PotionEffectType.SLOWNESS,
            PotionEffectType.WEAKNESS,
            PotionEffectType.MINING_FATIGUE,
            PotionEffectType.BLINDNESS,
            PotionEffectType.DARKNESS,
            PotionEffectType.HUNGER,
            PotionEffectType.NAUSEA,
            PotionEffectType.LEVITATION,
            PotionEffectType.UNLUCK,
            PotionEffectType.INFESTED,
            PotionEffectType.OOZING,
            PotionEffectType.WEAVING,
            PotionEffectType.WIND_CHARGED
    );

    private final WorldModule module;

    WorldRulesListener(@NotNull WorldModule module) {
        this.module = Objects.requireNonNull(module, "module must not be null");
    }

    // ==================== GUI 保护与交互 ====================

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGuiClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof WorldGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        module.handleGuiClick(player, holder, event.getRawSlot(), event.isRightClick());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGuiDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof WorldGuiHolder) {
            event.setCancelled(true);
        }
    }

    // ==================== 准入权限与离开坐标捕获 ====================

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleportAccessCheck(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || to.getWorld() == null) {
            return;
        }
        if (from.getWorld() != null && from.getWorld().equals(to.getWorld())) {
            return;
        }
        Player player = event.getPlayer();
        if (module.isJoinRedirecting(player.getUniqueId())) {
            return;
        }
        String targetWorld = to.getWorld().getName();
        if (!module.canAccessLocalWorld(player, targetWorld)) {
            event.setCancelled(true);
            module.notifyAccessDenied(player, targetWorld);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleportRecordDeparture(PlayerTeleportEvent event) {
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from == null || to == null || from.getWorld() == null || to.getWorld() == null) {
            return;
        }
        if (from.getWorld().equals(to.getWorld())) {
            return;
        }
        Player player = event.getPlayer();
        module.updateLocalPlayerWorld(player.getUniqueId(), to.getWorld().getName());
        // 跨服落地、spawn 首登/入服回主城重定向或死亡/重生离开原世界期间，绝不把途经/死亡坐标写入上次位置
        if (module.isJoinRedirecting(player.getUniqueId())
                || player.isDead()
                || module.isDeathDepartureGuarded(player.getUniqueId(), from.getWorld().getName())) {
            return;
        }
        module.recordDepartureLocation(player, from);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        World fromWorld = event.getFrom();
        World toWorld = player.getWorld();
        if (toWorld == null) {
            return;
        }
        module.updateLocalPlayerWorld(player.getUniqueId(), toWorld.getName());
        if (module.isJoinRedirecting(player.getUniqueId())) {
            module.handleWorldEnter(player, null, toWorld,
                    module.shouldRunActionsOnJoinRedirect(player.getUniqueId(), null), true);
            return;
        }
        if (fromWorld != null) {
            module.clearDeathDepartureGuard(player.getUniqueId(), fromWorld.getName());
            module.handleWorldLeave(player, fromWorld, true);
        }
        module.handleWorldEnter(player, fromWorld == null ? null : fromWorld.getName(), toWorld, true, true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        module.handlePlayerDeath(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        module.handlePlayerJoin(event.getPlayer());
    }

    // HIGH 优先级早于 CrossServerTeleportService#onPlayerQuit(MONITOR)，保证能准确识别查库/落地窗口内退服
    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerQuit(PlayerQuitEvent event) {
        module.handlePlayerQuit(event.getPlayer());
    }

    // ==================== 世界级规则控制 ====================

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        if (!event.isFlying()) {
            return;
        }
        Player player = event.getPlayer();
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        if (!module.isFlightAllowedForPlayer(player, world.getName())) {
            event.setCancelled(true);
            player.setFlying(false);
            player.setAllowFlight(false);
            module.notifyFlightBlocked(player, world.getName());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (!(event.getEntity() instanceof Player player) || !event.isGliding()) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        if (!module.isElytraAllowedForPlayer(player, world.getName())) {
            event.setCancelled(true);
            player.setGliding(false);
            module.notifyElytraBlocked(player, world.getName());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onElytraBoost(PlayerElytraBoostEvent event) {
        Player player = event.getPlayer();
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        if (!module.isElytraAllowedForPlayer(player, world.getName())) {
            event.setCancelled(true);
            event.setShouldConsume(false);
            if (player.isGliding()) {
                player.setGliding(false);
            }
            module.notifyElytraBlocked(player, world.getName());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        module.handleGameModeChange(event.getPlayer(), event.getNewGameMode());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        if (module.isCommandBlockedForPlayer(player, world.getName(), event.getMessage())) {
            event.setCancelled(true);
            module.notifyCommandBlocked(player, world.getName(), event.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        World world = victim.getWorld();
        if (world != null && module.isDamageDisabledInWorld(world.getName())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        World world = victim.getWorld();
        if (world == null) {
            return;
        }
        if (module.isDamageDisabledInWorld(world.getName())) {
            event.setCancelled(true);
            return;
        }
        if (!module.isPvpDisabledInWorld(world.getName())) {
            return;
        }
        Player attacker = TeamFriendlyFireListener.resolveAttacker(
                event.getDamager(),
                module.config().protectPetsInNoPvp()
        );
        if (attacker != null && !attacker.getUniqueId().equals(victim.getUniqueId())) {
            event.setCancelled(true);
            module.notifyPvpBlocked(attacker, world.getName());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPotionSplash(PotionSplashEvent event) {
        ProjectileSource source = event.getPotion().getShooter();
        if (!(source instanceof Player attacker)) {
            return;
        }
        boolean hasHarmful = false;
        for (PotionEffect effect : event.getPotion().getEffects()) {
            if (HARMFUL_POTION_EFFECTS.contains(effect.getType())) {
                hasHarmful = true;
                break;
            }
        }
        if (!hasHarmful) {
            return;
        }
        boolean blockedPvp = false;
        String blockedWorld = null;
        for (LivingEntity affected : event.getAffectedEntities()) {
            if (!(affected instanceof Player victim)) {
                continue;
            }
            World world = victim.getWorld();
            if (world == null) {
                continue;
            }
            if (module.isDamageDisabledInWorld(world.getName())) {
                event.setIntensity(victim, 0.0);
                continue;
            }
            if (!attacker.getUniqueId().equals(victim.getUniqueId()) && module.isPvpDisabledInWorld(world.getName())) {
                event.setIntensity(victim, 0.0);
                blockedPvp = true;
                blockedWorld = world.getName();
            }
        }
        if (blockedPvp && blockedWorld != null) {
            module.notifyPvpBlocked(attacker, blockedWorld);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAreaEffectCloudApply(AreaEffectCloudApplyEvent event) {
        AreaEffectCloud cloud = event.getEntity();
        if (!hasHarmfulCloudEffect(cloud)) {
            return;
        }
        ProjectileSource source = cloud.getSource();
        Player attacker = (source instanceof Player p) ? p : null;
        boolean blockedPvp = false;
        String blockedWorld = null;

        Iterator<LivingEntity> it = event.getAffectedEntities().iterator();
        while (it.hasNext()) {
            LivingEntity affected = it.next();
            if (!(affected instanceof Player victim)) {
                continue;
            }
            World world = victim.getWorld();
            if (world == null) {
                continue;
            }
            if (module.isDamageDisabledInWorld(world.getName())) {
                it.remove();
                continue;
            }
            if (attacker != null
                    && !attacker.getUniqueId().equals(victim.getUniqueId())
                    && module.isPvpDisabledInWorld(world.getName())) {
                it.remove();
                blockedPvp = true;
                blockedWorld = world.getName();
            }
        }
        if (blockedPvp && attacker != null && blockedWorld != null) {
            module.notifyPvpBlocked(attacker, blockedWorld);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityCombust(EntityCombustEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        World world = victim.getWorld();
        if (world == null) {
            return;
        }
        if (module.isDamageDisabledInWorld(world.getName())) {
            event.setCancelled(true);
            return;
        }
        if (event instanceof EntityCombustByEntityEvent byEntity && module.isPvpDisabledInWorld(world.getName())) {
            Player attacker = TeamFriendlyFireListener.resolveAttacker(
                    byEntity.getCombuster(),
                    module.config().protectPetsInNoPvp()
            );
            if (attacker != null && !attacker.getUniqueId().equals(victim.getUniqueId())) {
                event.setCancelled(true);
                module.notifyPvpBlocked(attacker, world.getName());
            }
        }
    }

    private static boolean hasHarmfulCloudEffect(@NotNull AreaEffectCloud cloud) {
        for (PotionEffect effect : cloud.getCustomEffects()) {
            if (HARMFUL_POTION_EFFECTS.contains(effect.getType())) {
                return true;
            }
        }
        try {
            PotionType baseType = cloud.getBasePotionType();
            if (baseType != null) {
                for (PotionEffect effect : baseType.getPotionEffects()) {
                    if (HARMFUL_POTION_EFFECTS.contains(effect.getType())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFoodLevelChange(FoodLevelChangeEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        if (module.isHungerDisabledInWorld(world.getName()) && event.getFoodLevel() < player.getFoodLevel()) {
            event.setCancelled(true);
        }
    }
}
