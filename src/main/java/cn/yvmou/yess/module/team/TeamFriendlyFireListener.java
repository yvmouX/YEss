package cn.yvmou.yess.module.team;

import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 全向队内免伤监听器。
 * <p>
 * 精准归因直接攻击、投射物（箭矢/三叉戟/雪球/火球/烟花/药水等）、滞留药水云（{@link AreaEffectCloud}）、
 * 点燃的 TNT（{@link TNTPrimed}）、唤魔者尖牙（{@link EvokerFangs}）、闪电（{@link LightningStrike}）
 * 以及驯服宠物（{@link Tameable}），在 {@code friendly_fire == false} 时拦截队长↔队员与队员↔队员间全部友伤。
 * </p>
 */
public final class TeamFriendlyFireListener implements Listener {

    private static final Set<PotionEffectType> HARMFUL_EFFECTS = Set.of(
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

    private final TeamModule module;
    private final Map<UUID, Long> lastNoticeMillis = new ConcurrentHashMap<>();

    public TeamFriendlyFireListener(@NotNull TeamModule module) {
        this.module = module;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        boolean protectPets = module.moduleConfig().getBoolean("friendly-fire-protect-pets", true);
        Player attacker = resolveAttacker(event.getDamager(), protectPets);
        if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        if (shouldBlockFriendlyFire(attacker.getUniqueId(), victim.getUniqueId())) {
            event.setCancelled(true);
            notifyFriendlyFireBlocked(attacker);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPotionSplash(PotionSplashEvent event) {
        if (!module.moduleConfig().getBoolean("friendly-fire-protect-potions", true)) {
            return;
        }
        ProjectileSource source = event.getPotion().getShooter();
        if (!(source instanceof Player attacker)) {
            return;
        }
        boolean hasHarmful = false;
        for (PotionEffect effect : event.getPotion().getEffects()) {
            if (HARMFUL_EFFECTS.contains(effect.getType())) {
                hasHarmful = true;
                break;
            }
        }
        if (!hasHarmful) {
            return;
        }
        boolean blockedAny = false;
        for (LivingEntity affected : event.getAffectedEntities()) {
            if (affected instanceof Player victim
                    && !attacker.getUniqueId().equals(victim.getUniqueId())
                    && shouldBlockFriendlyFire(attacker.getUniqueId(), victim.getUniqueId())) {
                event.setIntensity(victim, 0.0);
                blockedAny = true;
            }
        }
        if (blockedAny) {
            notifyFriendlyFireBlocked(attacker);
        }
    }

    public boolean shouldBlockFriendlyFire(@NotNull UUID attackerUuid, @NotNull UUID victimUuid) {
        if (attackerUuid.equals(victimUuid)) {
            return false;
        }
        TeamData attackerTeam = module.cache().getTeamByPlayer(attackerUuid);
        if (attackerTeam == null || attackerTeam.friendlyFire()) {
            return false;
        }
        return attackerTeam.hasMember(victimUuid);
    }

    /**
     * 解析直接与间接伤害来源的玩家归属（支持直击、投射物、滞留药水云、TNT、尖牙、闪电、驯服宠物）。
     */
    @Nullable
    public static Player resolveAttacker(@Nullable Entity damager, boolean includeTamedPets) {
        if (damager == null) {
            return null;
        }
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return player;
            }
        }
        if (damager instanceof AreaEffectCloud cloud) {
            ProjectileSource source = cloud.getSource();
            if (source instanceof Player player) {
                return player;
            }
        }
        if (damager instanceof TNTPrimed tnt) {
            Entity source = tnt.getSource();
            if (source instanceof Player player) {
                return player;
            }
            if (source != null && source != damager) {
                return resolveAttacker(source, includeTamedPets);
            }
        }
        if (damager instanceof EvokerFangs fangs) {
            LivingEntity owner = fangs.getOwner();
            if (owner instanceof Player player) {
                return player;
            }
        }
        if (damager instanceof LightningStrike strike) {
            Entity cause = strike.getCausingEntity();
            if (cause instanceof Player player) {
                return player;
            }
        }
        if (includeTamedPets && damager instanceof Tameable tameable && tameable.isTamed()) {
            if (tameable.getOwner() instanceof Player owner) {
                return owner;
            }
        }
        return null;
    }

    private void notifyFriendlyFireBlocked(@NotNull Player attacker) {
        long cooldownMs = Math.max(0L, module.moduleConfig().getLong("friendly-fire-notice-cooldown-ms", 2000L));
        long now = System.currentTimeMillis();
        long prev = lastNoticeMillis.getOrDefault(attacker.getUniqueId(), 0L);
        if (now - prev >= cooldownMs) {
            lastNoticeMillis.put(attacker.getUniqueId(), now);
            module.sendFriendlyFireBlockedNotice(attacker);
        }
    }

    public void clearState() {
        lastNoticeMillis.clear();
    }
}
