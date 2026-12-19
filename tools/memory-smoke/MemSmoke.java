import io.github.xiaod.deepseekcompanion.bot.MemoryStore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 离线冒烟：不碰游戏，只验证记忆文件夹的读写/索引/搜索/重建/覆盖语义。 */
public class MemSmoke {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("bfmem");
        Path world = MemoryStore.worldDir(root, "全链验收2");
        System.out.println("world dir = " + world);

        String a = MemoryStore.append(world, "stashes", "chest_-135_33_39", "铁箱子 (-135 33 39)", "铁锭 x32\n圆石 x64");
        String b = MemoryStore.append(world, "routes", "", "北边铁矿", "沿河往北 120 格，洞里三层有铁矿");
        String c = MemoryStore.append(world, "lessons", "", "东边没树", "往东 300 格是平原，别再去");
        String d = MemoryStore.append(world, "notes", "", "第一步", "先挖够 10 个木头");
        System.out.println("written: " + List.of(a, b, c, d));
        System.out.println("count = " + MemoryStore.count(world));

        // 同一 key 覆盖：条数不变，文件内容更新
        MemoryStore.append(world, "stashes", "chest_-135_33_39", "铁箱子 (-135 33 39)", "铁锭 x10");
        System.out.println("after overwrite count = " + MemoryStore.count(world));
        System.out.println("file body:\n" + MemoryStore.readFile(world, a, 20));

        System.out.println("-- index tail 2 --");
        MemoryStore.indexTail(world, 2).forEach(l -> System.out.println(l));

        System.out.println("-- search 铁 --");
        MemoryStore.search(world, "铁", 5).forEach(h -> System.out.println(h + " @ " + h.relPath()));

        System.out.println("-- path traversal guard --");
        System.out.println(MemoryStore.readFile(world, "../../etc/passwd", 5));

        // 索引丢了也能重建
        Files.deleteIfExists(world.resolve("INDEX.md"));
        System.out.println("rebuilt = " + MemoryStore.rebuild(world) + ", count now = " + MemoryStore.count(world));

        // 大量写入不炸（淘汰逻辑）：超过 300 个文件后，索引里不能还留着已删掉的行
        for (int i = 0; i < 320; i++) {
            MemoryStore.append(world, "notes", "n" + i, "第 " + i + " 条", "内容 " + i);
        }
        System.out.println("after bulk count = " + MemoryStore.count(world));
        int lines = MemoryStore.indexTail(world, 1000).size();
        int files = 0;
        for (String kind : new String[]{"notes", "stashes", "routes", "lessons"}) {
            java.nio.file.Path dir = world.resolve(kind);
            if (java.nio.file.Files.isDirectory(dir)) {
                try (var s = java.nio.file.Files.list(dir)) {
                    files += (int) s.filter(p -> p.getFileName().toString().endsWith(".md")).count();
                }
            }
        }
        boolean missing = false;
        for (String line : MemoryStore.indexTail(world, 1000)) {
            int at = line.lastIndexOf(" | ");
            if (at < 0) {
                continue;
            }
            String rel = line.substring(at + 3).strip();
            if (!java.nio.file.Files.exists(world.resolve(rel))) {
                missing = true;
                System.out.println("STALE INDEX LINE: " + line);
            }
        }
        System.out.println("index lines = " + lines + ", files = " + files + ", stale = " + missing);
        if (missing || lines != files) {
            throw new IllegalStateException("index out of sync after eviction");
        }
        System.out.println("SMOKE OK");
    }
}
