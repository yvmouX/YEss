package cn.yvmou.yess.module.flight;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Locale;

/**
 * Vault 经济系统软挂钩（纯反射读取 {@code RegisteredServiceProvider<Economy>}，
 * 服务端未安装 Vault 或未挂载经济提供者时安全降级，绝不触发 {@link NoClassDefFoundError}）。
 */
public final class VaultEconomyHook {

    public static final String CLASS_ECONOMY = "net.milkbowl.vault.economy.Economy";
    public static final String CLASS_ECONOMY_RESPONSE = "net.milkbowl.vault.economy.EconomyResponse";

    public record WithdrawResult(
            boolean success,
            double newBalance,
            @NotNull String errorMessage
    ) {
    }

    private volatile Handles handles;
    private volatile boolean resolutionAttempted;

    public boolean isAvailable() {
        return resolveEconomyProvider() != null;
    }

    public double getBalance(@NotNull OfflinePlayer player) {
        Handles h = resolveHandles();
        Object econ = resolveEconomyProvider();
        if (h == null || econ == null) {
            return 0.0;
        }
        try {
            Object result = h.econGetBalance.invoke(econ, player);
            return result instanceof Number num ? num.doubleValue() : 0.0;
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    public boolean has(@NotNull OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount < 0.0) {
            return false;
        }
        Handles h = resolveHandles();
        Object econ = resolveEconomyProvider();
        if (h == null || econ == null) {
            return false;
        }
        try {
            Object result = h.econHas.invoke(econ, player, amount);
            return Boolean.TRUE.equals(result);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 原子扣款并严格校验 {@code EconomyResponse#transactionSuccess()}。
     */
    @NotNull
    public WithdrawResult withdraw(@NotNull OfflinePlayer player, double amount) {
        if (!Double.isFinite(amount) || amount <= 0.0) {
            return new WithdrawResult(false, 0.0, "Invalid amount");
        }
        Handles h = resolveHandles();
        Object econ = resolveEconomyProvider();
        if (h == null || econ == null) {
            return new WithdrawResult(false, 0.0, "Vault economy unavailable");
        }
        try {
            Object resp = h.econWithdraw.invoke(econ, player, amount);
            if (resp == null) {
                return new WithdrawResult(false, getBalance(player), "Null EconomyResponse");
            }
            boolean ok = Boolean.TRUE.equals(h.respTransactionSuccess.invoke(resp));
            double balance = 0.0;
            if (h.respBalanceField != null) {
                Object balObj = h.respBalanceField.get(resp);
                if (balObj instanceof Number num) {
                    balance = num.doubleValue();
                }
            }
            String errMsg = "";
            if (h.respErrorField != null) {
                Object errObj = h.respErrorField.get(resp);
                if (errObj instanceof String s) {
                    errMsg = s;
                }
            }
            return new WithdrawResult(ok, balance, errMsg);
        } catch (Throwable ex) {
            return new WithdrawResult(false, 0.0, ex.getMessage() == null ? "Economy error" : ex.getMessage());
        }
    }

    @Nullable
    public String currencyName() {
        Handles h = resolveHandles();
        Object econ = resolveEconomyProvider();
        if (h == null || econ == null) {
            return null;
        }
        if (h.econCurrencySingular != null) {
            try {
                Object res = h.econCurrencySingular.invoke(econ);
                if (res instanceof String s && !s.isBlank()) {
                    return s.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        if (h.econCurrencyPlural != null) {
            try {
                Object res = h.econCurrencyPlural.invoke(econ);
                if (res instanceof String s && !s.isBlank()) {
                    return s.trim();
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    @NotNull
    public String format(double amount, @NotNull String fallbackSymbol) {
        Handles h = resolveHandles();
        Object econ = resolveEconomyProvider();
        if (h != null && econ != null && h.econFormat != null) {
            try {
                Object formatted = h.econFormat.invoke(econ, amount);
                if (formatted instanceof String s && !s.isBlank()) {
                    return s;
                }
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(amount - Math.rint(amount)) < 1e-6) {
            return String.format(Locale.ROOT, "%.0f %s", amount, fallbackSymbol);
        }
        return String.format(Locale.ROOT, "%.2f %s", amount, fallbackSymbol);
    }

    @Nullable
    private Object resolveEconomyProvider() {
        Handles h = resolveHandles();
        if (h == null) {
            return null;
        }
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(h.economyClass);
            if (rsp == null) {
                return null;
            }
            Object provider = rsp.getProvider();
            if (provider == null) {
                return null;
            }
            if (h.econIsEnabled != null && !Boolean.TRUE.equals(h.econIsEnabled.invoke(provider))) {
                return null;
            }
            return provider;
        } catch (Throwable ignored) {
            return null;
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
                ClassLoader cl = resolveVaultClassLoader();
                Handles resolved = new Handles(cl);
                this.handles = resolved;
                return resolved;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static ClassLoader resolveVaultClassLoader() {
        try {
            if (Bukkit.getServer() != null) {
                Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
                if (vault != null) {
                    return vault.getClass().getClassLoader();
                }
            }
        } catch (Throwable ignored) {
        }
        return VaultEconomyHook.class.getClassLoader();
    }

    private static final class Handles {
        final Class<?> economyClass;
        final Method econIsEnabled;
        final Method econGetBalance;
        final Method econHas;
        final Method econWithdraw;
        final Method econFormat;
        final Method econCurrencySingular;
        final Method econCurrencyPlural;
        final Method respTransactionSuccess;
        final Field respBalanceField;
        final Field respErrorField;

        Handles(@NotNull ClassLoader cl) throws Exception {
            this.economyClass = Class.forName(CLASS_ECONOMY, true, cl);
            Class<?> respClass = Class.forName(CLASS_ECONOMY_RESPONSE, true, cl);

            this.econIsEnabled = findMethod(economyClass, "isEnabled");
            this.econGetBalance = economyClass.getMethod("getBalance", OfflinePlayer.class);
            this.econHas = economyClass.getMethod("has", OfflinePlayer.class, double.class);
            this.econWithdraw = economyClass.getMethod("withdrawPlayer", OfflinePlayer.class, double.class);
            this.econFormat = findMethod(economyClass, "format", double.class);
            this.econCurrencySingular = findMethod(economyClass, "currencyNameSingular");
            this.econCurrencyPlural = findMethod(economyClass, "currencyNamePlural");
            this.respTransactionSuccess = respClass.getMethod("transactionSuccess");
            this.respBalanceField = findField(respClass, "balance");
            this.respErrorField = findField(respClass, "errorMessage");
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
        private static Field findField(Class<?> owner, String name) {
            try {
                return owner.getField(name);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
