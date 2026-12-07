package cn.yvmou.yess.sync;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * 通用传送请求参数（用于 {@link CrossServerTeleportService}）。
 */
public final class TeleportOptions {

    private final Integer warmupSeconds;
    private final Boolean cancelOnMove;
    private final Boolean cancelOnDamage;
    private final Boolean safeLocation;
    private final boolean bypassWarmup;
    private final boolean silent;
    private final boolean suppressSuccessMessage;
    private final String reason;

    private TeleportOptions(Builder b) {
        this.warmupSeconds = b.warmupSeconds;
        this.cancelOnMove = b.cancelOnMove;
        this.cancelOnDamage = b.cancelOnDamage;
        this.safeLocation = b.safeLocation;
        this.bypassWarmup = b.bypassWarmup;
        this.silent = b.silent;
        this.suppressSuccessMessage = b.suppressSuccessMessage;
        this.reason = b.reason;
    }

    @NotNull
    public static TeleportOptions defaults() {
        return new Builder().build();
    }

    @NotNull
    public static TeleportOptions instant(@Nullable String reason) {
        return instant(reason, false);
    }

    @NotNull
    public static TeleportOptions instant(@Nullable String reason, boolean suppressSuccessMessage) {
        return new Builder()
                .warmupSeconds(0)
                .bypassWarmup(true)
                .suppressSuccessMessage(suppressSuccessMessage)
                .reason(reason)
                .build();
    }

    @NotNull
    public static Builder builder() {
        return new Builder();
    }

    @Nullable
    public Integer warmupSeconds() {
        return warmupSeconds;
    }

    @Nullable
    public Boolean cancelOnMove() {
        return cancelOnMove;
    }

    @Nullable
    public Boolean cancelOnDamage() {
        return cancelOnDamage;
    }

    @Nullable
    public Boolean safeLocation() {
        return safeLocation;
    }

    public boolean bypassWarmup() {
        return bypassWarmup;
    }

    public boolean silent() {
        return silent;
    }

    public boolean suppressSuccessMessage() {
        return suppressSuccessMessage;
    }

    @Nullable
    public String reason() {
        return reason;
    }

    public static final class Builder {
        private Integer warmupSeconds;
        private Boolean cancelOnMove;
        private Boolean cancelOnDamage;
        private Boolean safeLocation;
        private boolean bypassWarmup;
        private boolean silent;
        private boolean suppressSuccessMessage;
        private String reason;

        @NotNull
        public Builder warmupSeconds(int seconds) {
            this.warmupSeconds = Math.max(0, seconds);
            return this;
        }

        @NotNull
        public Builder cancelOnMove(boolean cancelOnMove) {
            this.cancelOnMove = cancelOnMove;
            return this;
        }

        @NotNull
        public Builder cancelOnDamage(boolean cancelOnDamage) {
            this.cancelOnDamage = cancelOnDamage;
            return this;
        }

        @NotNull
        public Builder safeLocation(boolean safeLocation) {
            this.safeLocation = safeLocation;
            return this;
        }

        @NotNull
        public Builder bypassWarmup(boolean bypassWarmup) {
            this.bypassWarmup = bypassWarmup;
            return this;
        }

        @NotNull
        public Builder silent(boolean silent) {
            this.silent = silent;
            return this;
        }

        @NotNull
        public Builder suppressSuccessMessage(boolean suppressSuccessMessage) {
            this.suppressSuccessMessage = suppressSuccessMessage;
            return this;
        }

        @NotNull
        public Builder reason(@Nullable String reason) {
            this.reason = reason;
            return this;
        }

        @NotNull
        public TeleportOptions build() {
            return new TeleportOptions(this);
        }
    }
}
