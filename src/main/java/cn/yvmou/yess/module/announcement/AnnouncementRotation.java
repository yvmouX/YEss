package cn.yvmou.yess.module.announcement;

import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 定时公告轮播 / 随机索引状态机（线程安全，可独立单测）。
 */
public final class AnnouncementRotation {

    private final List<AnnouncementConfig.AnnouncementEntry> entries;
    private final AnnouncementConfig.RotationMode mode;
    private final Random random;

    private int nextSequentialIndex = 0;
    private int lastIndex = -1;

    public AnnouncementRotation(
            @NotNull List<AnnouncementConfig.AnnouncementEntry> entries,
            @NotNull AnnouncementConfig.RotationMode mode
    ) {
        this(entries, mode, null);
    }

    public AnnouncementRotation(
            @NotNull List<AnnouncementConfig.AnnouncementEntry> entries,
            @NotNull AnnouncementConfig.RotationMode mode,
            Random random
    ) {
        this.entries = List.copyOf(entries);
        this.mode = mode;
        this.random = random;
    }

    public int size() {
        return entries.size();
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * 按当前模式（SEQUENTIAL / RANDOM）推进并返回下一条公告索引（0-based），列表为空返回 {@code -1}。
     */
    public synchronized int nextIndex() {
        int size = entries.size();
        if (size == 0) {
            return -1;
        }
        if (size == 1) {
            lastIndex = 0;
            nextSequentialIndex = 0;
            return 0;
        }
        if (mode == AnnouncementConfig.RotationMode.RANDOM) {
            Random rng = random != null ? random : ThreadLocalRandom.current();
            int picked = rng.nextInt(size);
            if (picked == lastIndex) {
                picked = (picked + 1 + rng.nextInt(size - 1)) % size;
            }
            lastIndex = picked;
            return picked;
        }
        int current = nextSequentialIndex % size;
        nextSequentialIndex = (current + 1) % size;
        lastIndex = current;
        return current;
    }

    @NotNull
    public Optional<AnnouncementConfig.AnnouncementEntry> nextEntry() {
        int idx = nextIndex();
        return idx < 0 ? Optional.empty() : Optional.of(entries.get(idx));
    }

    /**
     * 按面向管理员的 1-based 序号获取公告条目。
     */
    @NotNull
    public Optional<AnnouncementConfig.AnnouncementEntry> getByOneBasedIndex(int oneBasedIndex) {
        int idx = oneBasedIndex - 1;
        if (idx < 0 || idx >= entries.size()) {
            return Optional.empty();
        }
        return Optional.of(entries.get(idx));
    }

    public synchronized int lastIndex() {
        return lastIndex;
    }
}
