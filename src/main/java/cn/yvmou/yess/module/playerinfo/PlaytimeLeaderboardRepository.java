package cn.yvmou.yess.module.playerinfo;

import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 基于核心表 {@code {prefix}players} 的全网游玩时长排行榜异步查询仓储（兼容 SQLite 与 MySQL）。
 */
public final class PlaytimeLeaderboardRepository {

    public record PlaytimeEntry(
            int rank,
            @NotNull UUID uuid,
            @NotNull String name,
            long playtimeSeconds,
            @NotNull String lastServer
    ) {
    }

    public record LeaderboardPage(
            int page,
            int totalPages,
            int totalEntries,
            @NotNull List<PlaytimeEntry> entries
    ) {
    }

    private final StorageManager storage;

    public PlaytimeLeaderboardRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    /**
     * 异步查询指定页码的游玩时长排行榜。
     */
    @NotNull
    public CompletableFuture<LeaderboardPage> queryPageAsync(int requestedPage, int pageSize, int maxEntries) {
        int safePageSize = Math.max(1, pageSize);
        int safeMax = Math.max(safePageSize, maxEntries);
        return storage.supplyAsync(conn -> queryPage(conn, requestedPage, safePageSize, safeMax));
    }

    @NotNull
    private LeaderboardPage queryPage(
            @NotNull java.sql.Connection conn,
            int requestedPage,
            int pageSize,
            int maxEntries
    ) throws SQLException {
        String table = storage.table("players");
        int totalPlayers = 0;
        try (PreparedStatement countPs = conn.prepareStatement("SELECT COUNT(*) FROM `" + table + "`");
             ResultSet rs = countPs.executeQuery()) {
            if (rs.next()) {
                totalPlayers = rs.getInt(1);
            }
        }
        int cappedTotal = Math.min(totalPlayers, maxEntries);
        if (cappedTotal <= 0) {
            return new LeaderboardPage(1, 1, 0, List.of());
        }

        int totalPages = Math.max(1, (cappedTotal + pageSize - 1) / pageSize);
        int page = Math.max(1, Math.min(requestedPage, totalPages));
        int offset = (page - 1) * pageSize;
        int limit = Math.min(pageSize, cappedTotal - offset);

        String sql = "SELECT `uuid`, `name`, `playtime_seconds`, `last_server` "
                + "FROM `" + table + "` "
                + "ORDER BY `playtime_seconds` DESC, `last_seen` DESC "
                + "LIMIT ? OFFSET ?";

        List<PlaytimeEntry> entries = new ArrayList<>(limit);
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            ps.setInt(2, offset);
            try (ResultSet rs = ps.executeQuery()) {
                int rank = offset + 1;
                while (rs.next()) {
                    entries.add(new PlaytimeEntry(
                            rank++,
                            UUID.fromString(rs.getString("uuid")),
                            rs.getString("name"),
                            Math.max(0L, rs.getLong("playtime_seconds")),
                            rs.getString("last_server")
                    ));
                }
            }
        }
        return new LeaderboardPage(page, totalPages, cappedTotal, entries);
    }
}
