package io.github.xiaod.deepseekcompanion.bot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.xiaod.deepseekcompanion.DeepseekCompanionClient;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.math.BlockPos;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 跨会话记忆：家在哪、哪个箱子存过东西、上次为什么失败。
 *
 * <p>不存"对话"，只存**下次还会用到的事实**。JSON 落在 {@code config/bigfatfish-memory.json}，
 * 人类可读、可手改、损坏就重建，永远不会让游戏启动失败。</p>
 */
public final class Memory {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int MAX_FAILURES = 20;
    private static final int MAX_STASHES = 32;

    /** 落盘结构。字段保持简单，方便人手改。 */
    public static final class Data {
        public String homeDimension = "";
        public int homeX;
        public int homeY;
        public int homeZ;
        public boolean homeSet;
        public String lastOwner = "";
        public List<Stash> stashes = new ArrayList<>();
        public List<Failure> failures = new ArrayList<>();
    }

    public static final class Stash {
        public String dimension = "";
        public int x;
        public int y;
        public int z;
        public String hint = "";
        public long updatedAt;
    }

    public static final class Failure {
        public String goal = "";
        public String reason = "";
        public long at;
    }

    private static Data data;
    private static boolean dirty;

    private Memory() {
    }

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("bigfatfish-memory.json");
    }

    public static synchronized Data get() {
        if (data == null) {
            load();
        }
        return data;
    }

    private static synchronized void load() {
        Path path = file();
        Data loaded = null;
        try {
            if (Files.isRegularFile(path)) {
                loaded = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), Data.class);
            }
        } catch (Exception error) {
            DeepseekCompanionClient.LOGGER.warn("[XiaoD] memory file unreadable, starting fresh", error);
        }
        if (loaded == null) {
            loaded = new Data();
        }
        if (loaded.stashes == null) {
            loaded.stashes = new ArrayList<>();
        }
        if (loaded.failures == null) {
            loaded.failures = new ArrayList<>();
        }
        data = loaded;
    }

    public static synchronized void save() {
        if (data == null) {
            return;
        }
        try {
            Files.createDirectories(file().getParent());
            Files.writeString(file(), GSON.toJson(data), StandardCharsets.UTF_8);
            dirty = false;
        } catch (Exception error) {
            DeepseekCompanionClient.LOGGER.warn("[XiaoD] cannot write memory file", error);
        }
    }

    public static synchronized void flushIfDirty() {
        if (dirty) {
            save();
        }
    }

    // ---------------------------------------------------------------- home

    public static synchronized void setHome(BlockPos pos, String dimension) {
        Data d = get();
        d.homeSet = true;
        d.homeDimension = dimension == null ? "" : dimension;
        d.homeX = pos.getX();
        d.homeY = pos.getY();
        d.homeZ = pos.getZ();
        dirty = true;
        save();
    }

    public static synchronized void clearHome() {
        Data d = get();
        d.homeSet = false;
        d.homeDimension = "";
        dirty = true;
        save();
    }

    // -------------------------------------------------------------- stashes

    /** 记录一个存过东西的箱子位置（同坐标会覆盖）。 */
    public static synchronized void noteStash(BlockPos pos, String dimension, String hint) {
        if (pos == null) {
            return;
        }
        writeStashNote(pos, hint);
        String dim = dimension == null ? "" : dimension;
        Data d = get();
        for (Stash stash : d.stashes) {
            if (stash.x == pos.getX() && stash.y == pos.getY() && stash.z == pos.getZ()
                    && (stash.dimension == null ? "" : stash.dimension).equals(dim)) {
                stash.hint = hint == null ? "" : hint;
                stash.updatedAt = System.currentTimeMillis();
                dirty = true;
                save();
                return;
            }
        }
        Stash stash = new Stash();
        stash.dimension = dim;
        stash.x = pos.getX();
        stash.y = pos.getY();
        stash.z = pos.getZ();
        stash.hint = hint == null ? "" : hint;
        stash.updatedAt = System.currentTimeMillis();
        d.stashes.add(stash);
        while (d.stashes.size() > MAX_STASHES) {
            d.stashes.remove(0);
        }
        dirty = true;
        save();
    }

    /** 同时往玩法记忆文件夹里落一条：一条一个文件，方便人看和 AI 检索。 */
    private static void writeStashNote(BlockPos pos, String hint) {
        try {
            var mc = net.minecraft.client.MinecraftClient.getInstance();
            String key = "chest_" + pos.getX() + "_" + pos.getY() + "_" + pos.getZ();
            String title = "箱子 (" + pos.getX() + " " + pos.getY() + " " + pos.getZ() + ")";
            MemoryStore.append(worldStore(mc), "stashes", key, title, hint == null ? "" : hint);
        } catch (Throwable ignored) {
            // 记忆文件写失败不影响游戏
        }
    }

    /** 记忆里有没有哪个箱子提过这种物品（给"去箱子拿"提供依据）。 */
    public static synchronized boolean hasStashWith(String itemId) {        if (itemId == null) {
            return false;
        }
        for (Stash stash : get().stashes) {
            if (stash.hint != null && stash.hint.toLowerCase(java.util.Locale.ROOT).contains(itemId)) {
                return true;
            }
        }
        return false;
    }

    public static synchronized List<Stash> stashes() {
        return new ArrayList<>(get().stashes);
    }

    // ------------------------------------------------------------- failures

    public static synchronized void noteFailure(String goal, String reason) {
        Data d = get();
        Failure failure = new Failure();
        failure.goal = goal == null ? "" : goal;
        failure.reason = reason == null ? "" : reason;
        failure.at = System.currentTimeMillis();
        d.failures.add(failure);
        noteLesson("acquire " + (goal == null ? "" : goal), "获取失败：" + (goal == null ? "" : goal), reason);
        while (d.failures.size() > MAX_FAILURES) {
            d.failures.remove(0);
        }
        dirty = true;
        save();
    }

    public static synchronized List<Failure> failures() {
        return new ArrayList<>(get().failures);
    }

    public static synchronized void setOwner(String name) {
        Data d = get();
        if (name != null && !name.isBlank() && !name.equals(d.lastOwner)) {
            d.lastOwner = name;
            dirty = true;
        }
    }

    // ------------------------------------------------------- 玩法记忆文件夹

    /** 技能库文件：跨存档共享的成功计划缓存。 */
    public static Path skillsFile() {
        return storeRoot().resolve(MemoryStore.SHARED).resolve("skills.txt");
    }

    /** 当前世界的 key / 维度（给技能库前提检查用；拿不到就返回空/unknown）。 */
    public static String currentWorldKey() {
        try {
            return worldKey(net.minecraft.client.MinecraftClient.getInstance());
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public static String currentDimension() {
        try {
            var mc = net.minecraft.client.MinecraftClient.getInstance();
            return mc.world == null ? "" : mc.world.getRegistryKey().getValue().toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 把一条失败教训写进玩法记忆（lessons 目录，一条一个文件）。 */
    public static void noteLesson(String key, String title, String body) {
        try {
            var mc = net.minecraft.client.MinecraftClient.getInstance();
            MemoryStore.append(worldStore(mc), "lessons", key == null ? "" : key,
                    title == null ? "教训" : title, body == null ? "" : body);
        } catch (Throwable ignored) {
            // 记忆文件写失败不影响游戏
        }
    }

    /** 玩法记忆根目录：{@code config/bigfatfish-memory/}。 */
    public static Path storeRoot() {
        return FabricLoader.getInstance().getConfigDir().resolve("bigfatfish-memory");
    }

    /**
     * 当前"世界"的 key：单人=存档目录名，多人=服务器地址。
     * 记忆按世界分文件夹，换存档不会串味。
     */
    public static String worldKey(net.minecraft.client.MinecraftClient mc) {
        try {
            if (mc == null) {
                return "unknown";
            }
            var server = mc.getCurrentServerEntry();
            if (server != null && server.address != null && !server.address.isBlank()) {
                return server.address;
            }
            // 单人：用"出生点坐标"当世界指纹（拿不到存档名，出生点对一个存档是稳定且唯一的）
            if (mc.world != null) {
                var spawn = mc.world.getSpawnPoint().getPos();
                return "sp_" + spawn.getX() + "_" + spawn.getY() + "_" + spawn.getZ();
            }
            return "singleplayer";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public static Path worldStore(net.minecraft.client.MinecraftClient mc) {
        return MemoryStore.worldDir(storeRoot(), worldKey(mc));
    }

    /** 写一条玩法笔记（kind 归一化，key 为空则用标题生成文件名）。 */
    public static String remember(net.minecraft.client.MinecraftClient mc, String kind, String key,
                                  String title, String body) {
        return MemoryStore.append(worldStore(mc), kind, key, title, body);
    }

    /** 查记忆：参数像类别就给最近几条，否则按关键词搜。 */
    public static String recall(net.minecraft.client.MinecraftClient mc, String arg, int limit) {
        Path dir = worldStore(mc);
        String text = arg == null ? "" : arg.strip();
        List<MemoryStore.Hit> hits = MemoryStore.search(dir, text, Math.max(1, limit));
        if (hits.isEmpty()) {
            return MemoryStore.count(dir) == 0
                    ? "这个存档还没有玩法笔记（可以说 .xd remember stashes|箱子在哪|铁锭在出生点东边）"
                    : "没找到和「" + text + "」相关的记忆";
        }
        StringBuilder sb = new StringBuilder("玩法记忆：");
        for (MemoryStore.Hit hit : hits) {
            sb.append("\n- ").append(hit);
        }
        return sb.toString();
    }

    /** 快照里的一行：条数 + 最近两条标题（不读正文，省 token）。 */
    public static String storeSummary(net.minecraft.client.MinecraftClient mc) {
        try {
            Path world = worldStore(mc);
            int mine = MemoryStore.count(world);
            int shared = MemoryStore.count(MemoryStore.worldDir(storeRoot(), MemoryStore.SHARED));
            if (mine == 0 && shared == 0) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("本世界 ").append(mine).append(" 条");
            if (shared > 0) {
                sb.append(" / 共享 ").append(shared).append(" 条");
            }
            List<String> tail = MemoryStore.indexTail(world, 2);
            List<String> titles = new ArrayList<>();
            for (String line : tail) {
                String title = MemoryStore.titleOf(line);
                if (!title.isBlank()) {
                    titles.add(title);
                }
            }
            if (!titles.isEmpty()) {
                sb.append("（最近：").append(String.join("；", titles)).append("）");
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 给模型看的一行摘要（很短，容易进提示词）。 */
    public static synchronized String summary() {
        Data d = get();
        StringBuilder sb = new StringBuilder();
        if (d.homeSet) {
            sb.append("家 ").append(d.homeX).append(' ').append(d.homeY).append(' ').append(d.homeZ);
        } else {
            sb.append("家未设");
        }
        sb.append(" | 已知箱子 ").append(d.stashes.size()).append(" 个");
        if (!d.failures.isEmpty()) {
            Failure last = d.failures.get(d.failures.size() - 1);
            sb.append(" | 上次失败：").append(last.goal).append("（").append(last.reason).append("）");
        }
        return sb.toString();
    }
}
