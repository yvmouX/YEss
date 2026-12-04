package cn.yvmou.yess.module.teleport;

import cn.yvmou.ylib.module.ModuleContext;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 100% Paper / Folia / Canvas 区域线程安全的异步随机落点探测器。
 * <p>
 * 每次候选坐标探测均先通过 {@link World#getChunkAtAsync(int, int, boolean)} 异步加载目标区块，
 * 再切入目标坐标所在的区域线程执行方块安全性校验，严禁在异步或错误区域线程直接读取方块。
 * </p>
 */
public final class SafeRandomTeleportFinder {

    public record SearchOptions(
            int minRadius,
            int maxRadius,
            double centerX,
            double centerZ,
            boolean respectWorldBorder,
            int maxAttempts,
            int minY,
            int maxY,
            boolean avoidLeaves
    ) {
        public SearchOptions {
            minRadius = Math.max(0, minRadius);
            maxRadius = Math.max(minRadius + 1, maxRadius);
            maxAttempts = Math.max(1, maxAttempts);
        }
    }

    private static final Set<Material> UNSAFE_FLOOR_MATERIALS = Set.of(
            Material.LAVA,
            Material.WATER,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.MAGMA_BLOCK,
            Material.CACTUS,
            Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE,
            Material.SWEET_BERRY_BUSH,
            Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE,
            Material.WITHER_ROSE,
            Material.COBWEB
    );

    private static final Set<Material> UNSAFE_BODY_MATERIALS = Set.of(
            Material.LAVA,
            Material.WATER,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE,
            Material.SWEET_BERRY_BUSH,
            Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE,
            Material.WITHER_ROSE,
            Material.COBWEB
    );

    private SafeRandomTeleportFinder() {
    }

    @NotNull
    public static CompletableFuture<Optional<Location>> findSafeLocationAsync(
            @NotNull ModuleContext context,
            @NotNull World world,
            @NotNull SearchOptions options
    ) {
        CompletableFuture<Optional<Location>> result = new CompletableFuture<>();
        attemptSearch(context, world, options, 1, result);
        return result;
    }

    private static void attemptSearch(
            @NotNull ModuleContext context,
            @NotNull World world,
            @NotNull SearchOptions options,
            int attempt,
            @NotNull CompletableFuture<Optional<Location>> result
    ) {
        if (result.isDone() || attempt > options.maxAttempts()) {
            result.complete(Optional.empty());
            return;
        }

        int[] xz = pickCandidateXZ(world, options);
        int bx = xz[0];
        int bz = xz[1];
        int chunkX = bx >> 4;
        int chunkZ = bz >> 4;

        loadChunkAsyncSafe(world, chunkX, chunkZ).whenComplete((chunk, err) -> {
            if (result.isDone()) {
                return;
            }
            if (err != null) {
                attemptSearch(context, world, options, attempt + 1, result);
                return;
            }
            Location regionAnchor = new Location(world, bx + 0.5, Math.max(world.getMinHeight() + 2, 64), bz + 0.5);
            context.runTask(regionAnchor, () -> {
                if (result.isDone()) {
                    return;
                }
                Location safe = findSafeYAtColumn(world, bx, bz, options.minY(), options.maxY(), options.avoidLeaves());
                if (safe != null) {
                    result.complete(Optional.of(safe));
                } else {
                    attemptSearch(context, world, options, attempt + 1, result);
                }
            });
        });
    }

    private static CompletableFuture<Chunk> loadChunkAsyncSafe(@NotNull World world, int chunkX, int chunkZ) {
        try {
            return world.getChunkAtAsync(chunkX, chunkZ, true);
        } catch (RuntimeException ex) {
            if (isUnimplemented(ex)) {
                // MockBukkit 或无异步区块加载环境回退为立即完成并交由区域线程检查
                return CompletableFuture.completedFuture(null);
            }
            throw ex;
        }
    }

    private static boolean isUnimplemented(@NotNull RuntimeException ex) {
        return ex instanceof UnsupportedOperationException
                || "UnimplementedOperationException".equals(ex.getClass().getSimpleName());
    }

    static int[] pickCandidateXZ(@NotNull World world, @NotNull SearchOptions options) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        double angle = rnd.nextDouble(0.0, Math.PI * 2.0);
        // 使用平方根采样使环内面积分布均匀
        double minSq = (double) options.minRadius() * options.minRadius();
        double maxSq = (double) options.maxRadius() * options.maxRadius();
        double radius = Math.sqrt(rnd.nextDouble(minSq, maxSq));

        double rawX = options.centerX() + Math.cos(angle) * radius;
        double rawZ = options.centerZ() + Math.sin(angle) * radius;

        if (options.respectWorldBorder()) {
            try {
                WorldBorder border = world.getWorldBorder();
                if (border != null && border.getSize() > 4.0) {
                    double half = border.getSize() / 2.0 - 4.0;
                    Location borderCenter = border.getCenter();
                    double minX = borderCenter.getX() - half;
                    double maxX = borderCenter.getX() + half;
                    double minZ = borderCenter.getZ() - half;
                    double maxZ = borderCenter.getZ() + half;
                    rawX = Math.max(minX, Math.min(maxX, rawX));
                    rawZ = Math.max(minZ, Math.min(maxZ, rawZ));
                }
            } catch (RuntimeException ex) {
                if (!isUnimplemented(ex)) {
                    throw ex;
                }
            }
        }
        return new int[]{(int) Math.floor(rawX), (int) Math.floor(rawZ)};
    }

    /**
     * 在当前区域线程内扫描指定列 {@code (bx, bz)} 的安全落点（可用于 {@code /rtp} 与 {@code /top}）。
     */
    @Nullable
    public static Location findSafeYAtColumn(
            @NotNull World world,
            int bx,
            int bz,
            int configuredMinY,
            int configuredMaxY,
            boolean avoidLeaves
    ) {
        int worldMin = world.getMinHeight() + 1;
        int worldMax = world.getMaxHeight() - 2;
        if (world.getEnvironment() == World.Environment.NETHER) {
            worldMax = Math.min(worldMax, 123);
        }
        int minY = Math.max(worldMin, configuredMinY);
        int maxY = Math.min(worldMax, configuredMaxY);
        if (minY > maxY) {
            return null;
        }

        // 对普通主世界与末地，优先从最高实心方块上方开始向下扫描以减少无效循环
        int scanTop = maxY;
        if (world.getEnvironment() != World.Environment.NETHER) {
            try {
                int highest = world.getHighestBlockYAt(bx, bz);
                if (highest >= minY - 1) {
                    scanTop = Math.min(maxY, highest + 2);
                }
            } catch (RuntimeException ignored) {
            }
        }

        for (int y = scanTop; y >= minY; y--) {
            if (isSafeLandingSpot(world, bx, y, bz, avoidLeaves)) {
                return new Location(world, bx + 0.5, y, bz + 0.5);
            }
        }
        return null;
    }

    public static boolean isSafeLandingSpot(@NotNull World world, int x, int y, int z, boolean avoidLeaves) {
        if (y <= world.getMinHeight() || y >= world.getMaxHeight() - 1) {
            return false;
        }
        Block floor = world.getBlockAt(x, y - 1, z);
        Block feet = world.getBlockAt(x, y, z);
        Block head = world.getBlockAt(x, y + 1, z);

        Material floorType = floor.getType();
        if (floorType.isAir() || !floorType.isSolid() || UNSAFE_FLOOR_MATERIALS.contains(floorType)) {
            return false;
        }
        if (avoidLeaves && floorType.name().endsWith("_LEAVES")) {
            return false;
        }
        if (isUnsafeOrBlockedBody(feet) || isUnsafeOrBlockedBody(head)) {
            return false;
        }
        return true;
    }

    private static boolean isUnsafeOrBlockedBody(@NotNull Block block) {
        Material type = block.getType();
        if (UNSAFE_BODY_MATERIALS.contains(type)) {
            return true;
        }
        if (type.isAir()) {
            return false;
        }
        try {
            return !block.isPassable();
        } catch (RuntimeException ex) {
            return type.isSolid();
        }
    }
}
