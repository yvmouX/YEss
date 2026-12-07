package cn.yvmou.yess.module.flight;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Dominion 领地免费飞行软挂钩（零硬编译依赖，纯反射适配 Dominion 4.9.x，
 * 完整验证于 {@code Dominion-4.9.10-release-lite.jar}）。
 * <p>
 * 权限判定策略（当 {@code requirePermission = true} 时）：
 * <ol>
 *     <li>若玩家为当前领地主人（{@code DominionDTO#getOwner()}），直接允许免费飞行。</li>
 *     <li>若 Dominion 自身启用了 {@code Flags.FLY}（{@code Flag#getEnable() == true}），
 *         使用 {@code DominionAPI#checkPrivilegeFlagSilence(DominionDTO, Flags.FLY, Player)} 精准遵循领地权限配置。</li>
 *     <li>若 Dominion 未启用内置 {@code Flags.FLY}（例如服主将领地飞行托管给本模块）：
 *         检查 {@code Flags.ADMIN}（领地管理员）以及在 {@code allowMembers = true} 时通过
 *         {@code DominionAPI#getMember(DominionDTO, UUID)} 判定领地成员，杜绝陌生访客被禁用 Flag 误放行。</li>
 * </ol>
 * </p>
 */
public final class DominionFlightHook {

    public static final String CLASS_DOMINION_API = "cn.lunadeer.dominion.api.DominionAPI";
    public static final String CLASS_DOMINION_DTO = "cn.lunadeer.dominion.api.dtos.DominionDTO";
    public static final String CLASS_FLAGS = "cn.lunadeer.dominion.api.dtos.flag.Flags";
    public static final String CLASS_FLAG = "cn.lunadeer.dominion.api.dtos.flag.Flag";
    public static final String CLASS_PRI_FLAG = "cn.lunadeer.dominion.api.dtos.flag.PriFlag";

    public record DominionFlightStatus(
            boolean inDominion,
            boolean freeFlightAllowed,
            @Nullable String dominionName
    ) {
        public static final DominionFlightStatus NONE = new DominionFlightStatus(false, false, null);
    }

    @FunctionalInterface
    public interface Provider {
        @NotNull
        DominionFlightStatus check(@NotNull Player player, @NotNull Location location, boolean requirePermission, boolean allowMembers);
    }

    private volatile Handles handles;
    private volatile boolean resolutionAttempted;
    private volatile Provider overrideProvider;

    public void setOverrideProvider(@Nullable Provider provider) {
        this.overrideProvider = provider;
    }

    public boolean isAvailable() {
        if (overrideProvider != null) {
            return true;
        }
        try {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Plugin domPlugin = Bukkit.getPluginManager().getPlugin("Dominion");
            if (domPlugin == null || !domPlugin.isEnabled()) {
                return false;
            }
            Handles h = resolveHandles();
            return h != null && h.apiGetInstance.invoke(null) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 检查玩家在指定位置是否位于 Dominion 领地内并具备免费飞行资格。
     */
    @NotNull
    public DominionFlightStatus evaluate(
            @NotNull Player player,
            @Nullable Location location,
            boolean requirePermission,
            boolean allowMembers
    ) {
        Objects.requireNonNull(player, "player must not be null");
        if (location == null || location.getWorld() == null) {
            return DominionFlightStatus.NONE;
        }
        Provider override = this.overrideProvider;
        if (override != null) {
            try {
                DominionFlightStatus res = override.check(player, location, requirePermission, allowMembers);
                return res == null ? DominionFlightStatus.NONE : res;
            } catch (Throwable ignored) {
                return DominionFlightStatus.NONE;
            }
        }

        if (!isPluginEnabled()) {
            return DominionFlightStatus.NONE;
        }
        Handles h = resolveHandles();
        if (h == null) {
            return DominionFlightStatus.NONE;
        }
        try {
            Object api = h.apiGetInstance.invoke(null);
            if (api == null) {
                return DominionFlightStatus.NONE;
            }
            Object dom = h.apiGetDominionByLoc.invoke(api, location);
            if (dom == null) {
                return DominionFlightStatus.NONE;
            }
            String domName = extractName(h, dom);
            if (!requirePermission) {
                return new DominionFlightStatus(true, true, domName);
            }

            UUID playerUuid = player.getUniqueId();
            Object ownerObj = h.dtoGetOwner.invoke(dom);
            if (playerUuid.equals(ownerObj)) {
                return new DominionFlightStatus(true, true, domName);
            }

            // 若 Dominion 开启了内置 FLY 权限旗标，直接由 Dominion 权限系统判定
            if (h.flagFly != null && isFlagEnabled(h, h.flagFly)) {
                boolean allowed = invokePrivilegeCheck(h, api, dom, location, h.flagFly, player);
                return new DominionFlightStatus(true, allowed, domName);
            }

            // Dominion 未开启内置 FLY 旗标时：允许领地管理员以及（可配）领地成员免费飞，严防访客蹭飞
            if (h.flagAdmin != null && isFlagEnabled(h, h.flagAdmin)
                    && invokePrivilegeCheck(h, api, dom, location, h.flagAdmin, player)) {
                return new DominionFlightStatus(true, true, domName);
            }
            if (allowMembers && h.apiGetMemberByUuid != null) {
                Object member = h.apiGetMemberByUuid.invoke(api, dom, playerUuid);
                if (member != null) {
                    return new DominionFlightStatus(true, true, domName);
                }
            }
            return new DominionFlightStatus(true, false, domName);
        } catch (Throwable ignored) {
            return DominionFlightStatus.NONE;
        }
    }

    /**
     * 在给定 {@link ClassLoader} 上验证本软挂钩所需的全部 Dominion 反射签名（空列表表示 100% 匹配）。
     */
    @NotNull
    public static List<String> verifyReflectionContract(@NotNull ClassLoader classLoader) {
        Objects.requireNonNull(classLoader, "classLoader must not be null");
        List<String> errors = new ArrayList<>();
        try {
            Class<?> apiClass = Class.forName(CLASS_DOMINION_API, false, classLoader);
            Class<?> dtoClass = Class.forName(CLASS_DOMINION_DTO, false, classLoader);
            Class<?> flagsClass = Class.forName(CLASS_FLAGS, false, classLoader);
            Class<?> flagClass = Class.forName(CLASS_FLAG, false, classLoader);
            Class<?> priFlagClass = Class.forName(CLASS_PRI_FLAG, false, classLoader);

            checkMethod(errors, apiClass, "getInstance");
            checkMethod(errors, apiClass, "getDominion", Location.class);
            checkMethod(errors, apiClass, "getMember", dtoClass, UUID.class);
            checkMethod(errors, apiClass, "checkPrivilegeFlagSilence", dtoClass, priFlagClass, Player.class);
            checkMethod(errors, dtoClass, "getOwner");
            checkMethod(errors, dtoClass, "getName");
            checkMethod(errors, flagClass, "getEnable");
            checkField(errors, flagsClass, "FLY");
            checkField(errors, flagsClass, "ADMIN");
        } catch (Throwable ex) {
            errors.add("Class resolution failed: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        return errors;
    }

    private static void checkMethod(List<String> errors, Class<?> owner, String name, Class<?>... params) {
        try {
            owner.getMethod(name, params);
        } catch (Throwable ex) {
            errors.add(owner.getName() + "#" + name + " -> " + ex.getMessage());
        }
    }

    private static void checkField(List<String> errors, Class<?> owner, String field) {
        try {
            owner.getField(field);
        } catch (Throwable ex) {
            errors.add(owner.getName() + "." + field + " -> " + ex.getMessage());
        }
    }

    private static boolean isPluginEnabled() {
        try {
            if (Bukkit.getServer() == null) {
                return false;
            }
            Plugin dom = Bukkit.getPluginManager().getPlugin("Dominion");
            return dom != null && dom.isEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    private Handles resolveHandles() {
        Handles cached = this.handles;
        if (cached != null) {
            return cached;
        }
        if (resolutionAttempted) {
            return null;
        }
        synchronized (this) {
            if (this.handles != null) {
                return this.handles;
            }
            if (this.resolutionAttempted) {
                return null;
            }
            this.resolutionAttempted = true;
            try {
                ClassLoader cl = resolveDominionClassLoader();
                Handles resolved = new Handles(cl);
                this.handles = resolved;
                return resolved;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static ClassLoader resolveDominionClassLoader() {
        try {
            Plugin dom = Bukkit.getPluginManager().getPlugin("Dominion");
            if (dom != null) {
                return dom.getClass().getClassLoader();
            }
        } catch (Throwable ignored) {
        }
        return DominionFlightHook.class.getClassLoader();
    }

    private static String extractName(Handles h, Object dom) {
        try {
            Object name = h.dtoGetName.invoke(dom);
            return name instanceof String s && !s.isBlank() ? s : "领地";
        } catch (Throwable ignored) {
            return "领地";
        }
    }

    private static boolean isFlagEnabled(Handles h, Object flag) {
        if (h.flagGetEnable == null) {
            return false;
        }
        try {
            Object enabled = h.flagGetEnable.invoke(flag);
            return Boolean.TRUE.equals(enabled);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean invokePrivilegeCheck(Handles h, Object api, Object dom, Location loc, Object priFlag, Player player) throws Throwable {
        if (h.apiCheckPriFlagSilenceByDto != null) {
            return Boolean.TRUE.equals(h.apiCheckPriFlagSilenceByDto.invoke(api, dom, priFlag, player));
        }
        if (h.apiCheckPriFlagSilenceByLoc != null) {
            return Boolean.TRUE.equals(h.apiCheckPriFlagSilenceByLoc.invoke(api, loc, priFlag, player));
        }
        if (h.apiCheckPriFlagByDto != null) {
            return Boolean.TRUE.equals(h.apiCheckPriFlagByDto.invoke(api, dom, priFlag, player));
        }
        return false;
    }

    private static final class Handles {
        final Method apiGetInstance;
        final Method apiGetDominionByLoc;
        final Method apiGetMemberByUuid;
        final Method apiCheckPriFlagSilenceByDto;
        final Method apiCheckPriFlagSilenceByLoc;
        final Method apiCheckPriFlagByDto;
        final Method dtoGetOwner;
        final Method dtoGetName;
        final Method flagGetEnable;
        final Object flagFly;
        final Object flagAdmin;

        Handles(ClassLoader cl) throws Exception {
            Class<?> apiClass = Class.forName(CLASS_DOMINION_API, true, cl);
            Class<?> dtoClass = Class.forName(CLASS_DOMINION_DTO, true, cl);
            Class<?> flagsClass = Class.forName(CLASS_FLAGS, true, cl);
            Class<?> flagClass = Class.forName(CLASS_FLAG, true, cl);
            Class<?> priFlagClass = Class.forName(CLASS_PRI_FLAG, true, cl);

            this.apiGetInstance = apiClass.getMethod("getInstance");
            this.apiGetDominionByLoc = apiClass.getMethod("getDominion", Location.class);
            this.apiGetMemberByUuid = findMethod(apiClass, "getMember", dtoClass, UUID.class);
            this.apiCheckPriFlagSilenceByDto = findMethod(apiClass, "checkPrivilegeFlagSilence", dtoClass, priFlagClass, Player.class);
            this.apiCheckPriFlagSilenceByLoc = findMethod(apiClass, "checkPrivilegeFlagSilence", Location.class, priFlagClass, Player.class);
            this.apiCheckPriFlagByDto = findMethod(apiClass, "checkPrivilegeFlag", dtoClass, priFlagClass, Player.class);
            this.dtoGetOwner = dtoClass.getMethod("getOwner");
            this.dtoGetName = dtoClass.getMethod("getName");
            this.flagGetEnable = findMethod(flagClass, "getEnable");
            this.flagFly = readOptionalStaticField(flagsClass, "FLY");
            this.flagAdmin = readOptionalStaticField(flagsClass, "ADMIN");
        }

        @Nullable
        private static Method findMethod(Class<?> owner, String name, Class<?>... params) {
            try {
                return owner.getMethod(name, params);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Nullable
        private static Object readOptionalStaticField(Class<?> owner, String fieldName) {
            try {
                Field field = owner.getField(fieldName);
                return field.get(null);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
