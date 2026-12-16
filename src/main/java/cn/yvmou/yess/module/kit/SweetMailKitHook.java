package cn.yvmou.yess.module.kit;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * SweetMail 零编译依赖反射软挂钩（供 {@link KitModule} 背包满时将溢出礼包物品打包寄送至玩家邮箱）。
 * <p>
 * 未安装或未启用 SweetMail 时静默降级（{@link #isAvailable()} 返回 {@code false}），零报错；
 * 发送失败或发生任意异常时安全返回 {@code false}，交由上层自动回退为掉落至脚下以杜绝丢物。
 * </p>
 */
public final class SweetMailKitHook {

    private static final String CLASS_IMAIL = "top.mrxiaom.sweetmail.IMail";
    private static final String CLASS_MAIL_DRAFT = "top.mrxiaom.sweetmail.IMail$MailDraft";
    private static final String CLASS_STATUS = "top.mrxiaom.sweetmail.IMail$Status";
    private static final String CLASS_ATTACHMENT_ITEM = "top.mrxiaom.sweetmail.attachments.AttachmentItem";

    /** 可注入发送后端（便于离线单测验证，生产期由反射绑定 SweetMail）。 */
    @FunctionalInterface
    public interface Backend {
        boolean sendItems(
                @NotNull OfflinePlayer receiver,
                @NotNull String senderDisplay,
                @NotNull String title,
                @NotNull String icon,
                @NotNull List<String> contentPages,
                @NotNull List<ItemStack> items,
                long expireAtMillis
        );
    }

    private volatile @Nullable Backend overrideBackend;
    private volatile @Nullable Backend reflectiveBackend;

    public SweetMailKitHook() {
        refresh();
    }

    /** 测试注入点：覆盖真实反射后端；传入 {@code null} 恢复自动反射探测。 */
    public void setOverrideBackend(@Nullable Backend overrideBackend) {
        this.overrideBackend = overrideBackend;
    }

    /** 重新探测并绑定运行期 SweetMail API（模块启用与重载时调用）。 */
    public void refresh() {
        try {
            if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("SweetMail")) {
                reflectiveBackend = null;
                return;
            }
            reflectiveBackend = ReflectiveBackend.bind();
        } catch (Throwable ignored) {
            reflectiveBackend = null;
        }
    }

    public boolean isAvailable() {
        return activeBackend() != null;
    }

    public boolean sendItems(
            @NotNull OfflinePlayer receiver,
            @NotNull String senderDisplay,
            @NotNull String title,
            @NotNull String icon,
            @NotNull List<String> contentPages,
            @NotNull List<ItemStack> items,
            long expireAtMillis
    ) {
        Objects.requireNonNull(receiver, "receiver must not be null");
        List<ItemStack> valid = filterAndCloneValidItems(items);
        if (valid.isEmpty()) {
            return true;
        }
        Backend backend = activeBackend();
        if (backend == null) {
            return false;
        }
        try {
            List<String> pages = contentPages == null ? List.of() : List.copyOf(contentPages);
            return backend.sendItems(receiver, senderDisplay, title, icon, pages, valid, expireAtMillis);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Nullable
    private Backend activeBackend() {
        Backend override = overrideBackend;
        if (override != null) {
            return override;
        }
        Backend bound = reflectiveBackend;
        if (bound != null) {
            return bound;
        }
        // 运行期若 SweetMail 晚于 YEss 启用，延迟重试绑定一次
        if (Bukkit.getServer() != null && Bukkit.getPluginManager().isPluginEnabled("SweetMail")) {
            refresh();
            return reflectiveBackend;
        }
        return null;
    }

    @NotNull
    private static List<ItemStack> filterAndCloneValidItems(@Nullable List<ItemStack> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        List<ItemStack> valid = new ArrayList<>(items.size());
        for (ItemStack item : items) {
            if (item != null && item.getType() != Material.AIR && item.getAmount() > 0) {
                valid.add(item.clone());
            }
        }
        return valid;
    }

    /**
     * 校验给定 {@link ClassLoader} 中 SweetMail JAR 的反射契约完整性（供自动化单测验证真实插件 JAR 签名）。
     */
    @NotNull
    public static List<String> verifyReflectionContract(@NotNull ClassLoader classLoader) {
        List<String> errors = new ArrayList<>();
        try {
            Class<?> iMailClass = Class.forName(CLASS_IMAIL, false, classLoader);
            Class<?> draftClass = Class.forName(CLASS_MAIL_DRAFT, false, classLoader);
            Class<?> statusClass = Class.forName(CLASS_STATUS, false, classLoader);
            Class<?> attachmentItemClass = Class.forName(CLASS_ATTACHMENT_ITEM, false, classLoader);

            checkMethod(errors, iMailClass, "api");
            checkMethod(errors, iMailClass, "createSystemMail", String.class);
            checkMethod(errors, draftClass, "setReceiver", OfflinePlayer.class);
            checkMethod(errors, draftClass, "setTitle", String.class);
            checkMethod(errors, draftClass, "setIcon", String.class);
            checkMethod(errors, draftClass, "setContent", List.class);
            checkMethod(errors, draftClass, "setAttachments", List.class);
            checkMethod(errors, draftClass, "setOutdate", long.class);
            checkMethod(errors, draftClass, "send");
            checkMethod(errors, statusClass, "ok");
            checkMethod(errors, attachmentItemClass, "build", ItemStack.class);
        } catch (Throwable ex) {
            errors.add("Failed to load SweetMail API classes: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        return errors;
    }

    private static void checkMethod(List<String> errors, Class<?> owner, String name, Class<?>... params) {
        try {
            owner.getMethod(name, params);
        } catch (NoSuchMethodException ex) {
            errors.add("Missing method " + owner.getName() + "#" + name);
        }
    }

    private static final class ReflectiveBackend implements Backend {

        private final Method apiMethod;
        private final Method createSystemMailMethod;
        private final Method setReceiverMethod;
        private final Method setTitleMethod;
        private final Method setIconMethod;
        private final Method setContentMethod;
        private final Method setAttachmentsMethod;
        private final Method setOutdateMethod;
        private final Method sendMethod;
        private final Method statusOkMethod;
        private final Method attachmentBuildMethod;

        private ReflectiveBackend(
                Method apiMethod,
                Method createSystemMailMethod,
                Method setReceiverMethod,
                Method setTitleMethod,
                Method setIconMethod,
                Method setContentMethod,
                Method setAttachmentsMethod,
                Method setOutdateMethod,
                Method sendMethod,
                Method statusOkMethod,
                Method attachmentBuildMethod
        ) {
            this.apiMethod = apiMethod;
            this.createSystemMailMethod = createSystemMailMethod;
            this.setReceiverMethod = setReceiverMethod;
            this.setTitleMethod = setTitleMethod;
            this.setIconMethod = setIconMethod;
            this.setContentMethod = setContentMethod;
            this.setAttachmentsMethod = setAttachmentsMethod;
            this.setOutdateMethod = setOutdateMethod;
            this.sendMethod = sendMethod;
            this.statusOkMethod = statusOkMethod;
            this.attachmentBuildMethod = attachmentBuildMethod;
        }

        static ReflectiveBackend bind() throws ReflectiveOperationException {
            Class<?> iMailClass = Class.forName(CLASS_IMAIL);
            Class<?> draftClass = Class.forName(CLASS_MAIL_DRAFT);
            Class<?> statusClass = Class.forName(CLASS_STATUS);
            Class<?> attachmentItemClass = Class.forName(CLASS_ATTACHMENT_ITEM);

            Method apiMethod = iMailClass.getMethod("api");
            Object apiInstance = apiMethod.invoke(null);
            if (apiInstance == null) {
                throw new IllegalStateException("SweetMail IMail.api() returned null");
            }

            return new ReflectiveBackend(
                    apiMethod,
                    iMailClass.getMethod("createSystemMail", String.class),
                    draftClass.getMethod("setReceiver", OfflinePlayer.class),
                    draftClass.getMethod("setTitle", String.class),
                    draftClass.getMethod("setIcon", String.class),
                    draftClass.getMethod("setContent", List.class),
                    draftClass.getMethod("setAttachments", List.class),
                    draftClass.getMethod("setOutdate", long.class),
                    draftClass.getMethod("send"),
                    statusClass.getMethod("ok"),
                    attachmentItemClass.getMethod("build", ItemStack.class)
            );
        }

        @Override
        public boolean sendItems(
                @NotNull OfflinePlayer receiver,
                @NotNull String senderDisplay,
                @NotNull String title,
                @NotNull String icon,
                @NotNull List<String> contentPages,
                @NotNull List<ItemStack> items,
                long expireAtMillis
        ) {
            try {
                List<Object> attachments = new ArrayList<>(items.size());
                for (ItemStack item : items) {
                    Object att = attachmentBuildMethod.invoke(null, item.clone());
                    if (att != null) {
                        attachments.add(att);
                    }
                }
                if (attachments.isEmpty()) {
                    return true;
                }

                Object api = apiMethod.invoke(null);
                if (api == null) {
                    return false;
                }
                Object draft = createSystemMailMethod.invoke(api, senderDisplay);
                if (draft == null) {
                    return false;
                }

                setReceiverMethod.invoke(draft, receiver);
                setTitleMethod.invoke(draft, title);
                setIconMethod.invoke(draft, icon);
                setContentMethod.invoke(draft, new ArrayList<>(contentPages));
                setAttachmentsMethod.invoke(draft, attachments);
                if (expireAtMillis > 0L) {
                    setOutdateMethod.invoke(draft, expireAtMillis);
                }
                Object status = sendMethod.invoke(draft);
                return status != null && Boolean.TRUE.equals(statusOkMethod.invoke(status));
            } catch (Throwable ignored) {
                return false;
            }
        }
    }
}
