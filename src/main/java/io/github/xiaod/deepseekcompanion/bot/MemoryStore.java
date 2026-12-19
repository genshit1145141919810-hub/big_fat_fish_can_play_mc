package io.github.xiaod.deepseekcompanion.bot;

import io.github.xiaod.deepseekcompanion.DeepseekCompanionClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 玩法记忆仓库：一条记忆一个 markdown 文件 + 同目录 INDEX.md 索引。
 *
 * <p>不碰游戏，纯文件操作（根目录由调用方给），所以可以脱离 Minecraft 单独测。
 * 目录结构：</p>
 *
 * <pre>
 * &lt;root&gt;/worlds/&lt;世界&gt;/INDEX.md
 * &lt;root&gt;/worlds/&lt;世界&gt;/stashes/chest_-135_33_39.md
 * &lt;root&gt;/worlds/&lt;世界&gt;/routes/iron-vein-north.md
 * &lt;root&gt;/worlds/&lt;世界&gt;/lessons/no-trees-this-way.md
 * &lt;root&gt;/worlds/&lt;世界&gt;/notes/2026-12-06-first-iron.md
 * &lt;root&gt;/shared/INDEX.md            （跨世界通用）
 * </pre>
 *
 * <p>索引每行一条：{@code - <kind> | <标题> | <时间> | <相对路径>}。同一个 key 再写会
 * 更新原文件和索引行，不会越写越多。所有写失败只记日志，不影响游戏。</p>
 */
public final class MemoryStore {
    /** 跨世界的记忆放在这个"世界"目录下。 */
    public static final String SHARED = "shared";
    public static final List<String> KINDS = List.of("notes", "stashes", "routes", "lessons");

    private static final int MAX_INDEX_LINES = 500;
    private static final int MAX_FILE_LINES = 60;
    private static final int MAX_FILES = 300;
    private static final int MAX_LINE_CHARS = 200;
    private static final int MAX_TITLE_CHARS = 60;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Pattern UNSAFE = Pattern.compile("[^\\p{L}\\p{N}_-]+");

    public record Hit(String kind, String title, String relPath, String line) {
        @Override
        public String toString() {
            return kind + "：" + title + "（" + relPath + "）";
        }
    }

    private MemoryStore() {
    }

    /** 某个世界（或 shared）的目录。 */
    public static Path worldDir(Path root, String worldKey) {
        String key = sanitizeKey(worldKey);
        return SHARED.equals(key) ? root.resolve(SHARED) : root.resolve("worlds").resolve(key);
    }

    /** 不合法字符换成 _，避免把模型给的标题拼进路径。 */
    public static String sanitizeKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        if (SHARED.equals(text)) {
            return SHARED;
        }
        String safe = UNSAFE.matcher(text).replaceAll("_");
        safe = safe.replaceAll("_+", "_");
        boolean lossy = !safe.equals(text); // 替换/折叠/截断过就可能撞名：加一段原串摘要区分
        if (safe.length() > 48) {
            safe = safe.substring(0, 48);
            lossy = true;
        }
        if (lossy) {
            safe = safe + "_" + Integer.toHexString(text.hashCode());
        }
        return safe.isBlank() ? "unknown" : safe;
    }

    public static String kindOf(String raw) {
        if (raw == null) {
            return "notes";
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        // 先按整词认（复数形式别被"去尾 s"坑了：stashes → stashe）
        switch (text) {
            case "stashes", "stash", "chest", "chests", "box", "boxes" -> {
                return "stashes";
            }
            case "routes", "route", "path", "paths", "resource", "resources" -> {
                return "routes";
            }
            case "lessons", "lesson", "mistake", "mistakes", "failure", "failures" -> {
                return "lessons";
            }
            case "notes", "note" -> {
                return "notes";
            }
            default -> {
            }
        }
        if (text.endsWith("s")) {
            text = text.substring(0, text.length() - 1);
        }
        return switch (text) {
            case "stash", "chest", "box" -> "stashes";
            case "route", "path", "resource" -> "routes";
            case "lesson", "mistake", "failure" -> "lessons";
            default -> "notes";
        };
    }

    // ------------------------------------------------------------------ 写

    /**
     * 写一条记忆。{@code key} 是稳定标识（同一 key 覆盖），空了就用标题生成。
     *
     * @return 相对路径；写失败返回 null
     */
    public static String append(Path worldDir, String kind, String key, String title, String body) {
        try {
            String kindDir = kindOf(kind);
            Files.createDirectories(worldDir.resolve(kindDir));
            String cleanTitle = oneLine(title, MAX_TITLE_CHARS);
            String slug = slugOf(key, cleanTitle, kindDir);
            Path file = worldDir.resolve(kindDir).resolve(slug + ".md");
            List<String> lines = new ArrayList<>();
            lines.add("# " + (cleanTitle.isEmpty() ? slug : cleanTitle));
            lines.add("");
            lines.add("kind: " + kindDir);
            lines.add("updated: " + ZonedDateTime.now().format(STAMP));
            lines.add("");
            String[] bodyLines = body == null ? new String[0] : body.split("\\R");
            for (String raw : bodyLines) {
                String line = oneLine(raw, MAX_LINE_CHARS);
                if (!line.isEmpty()) {
                    lines.add("- " + line);
                }
            }
            if (lines.size() > MAX_FILE_LINES) {
                lines = new ArrayList<>(lines.subList(0, MAX_FILE_LINES));
            }
            Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            String rel = kindDir + "/" + slug + ".md";
            updateIndex(worldDir, kindDir, cleanTitle.isEmpty() ? slug : cleanTitle, rel);
            evict(worldDir);
            return rel;
        } catch (Throwable error) {
            DeepseekCompanionClient.LOGGER.warn("[XiaoD] memory write failed", error);
            return null;
        }
    }

    private static String slugOf(String key, String title, String kindDir) {
        String base = (key == null || key.isBlank()) ? title : key;
        String safe = sanitizeKey(base);
        if ("unknown".equals(safe)) {
            safe = kindDir + "_" + Long.toHexString(System.currentTimeMillis());
        }
        // 箱子之类的坐标 key 想保留负号，sanitizeKey 已经保留了
        return safe;
    }

    private static void updateIndex(Path worldDir, String kind, String title, String rel) throws IOException {
        Path index = worldDir.resolve("INDEX.md");
        List<String> lines = readLines(index);
        String stamp = ZonedDateTime.now().format(STAMP);
        // 标题里不能有竖线：索引是按 " | " 分段的，标题带 | 会把字段切错位
        String safeTitle = title == null ? "" : title.replace('|', '｜').strip();
        String entry = "- " + kind + " | " + safeTitle + " | " + stamp + " | " + rel;
        boolean replaced = false;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).endsWith("| " + rel)) {
                lines.set(i, entry);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            lines.add(entry);
        }
        while (lines.size() > MAX_INDEX_LINES) {
            lines.remove(0);
        }
        Files.writeString(index, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    /** 索引里没有的文件补进去（进程崩在"写完文件、还没写索引"之间）。 */
    public static int rebuild(Path worldDir) {
        int fixed = 0;
        try {
            Path index = worldDir.resolve("INDEX.md");
            List<String> lines = readLines(index);
            for (String kind : KINDS) {
                Path dir = worldDir.resolve(kind);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> files = Files.list(dir)) {
                    for (Path file : files.sorted(Comparator.comparing(Path::toString)).toList()) {
                        String name = file.getFileName().toString();
                        if (!name.endsWith(".md")) {
                            continue;
                        }
                        String rel = kind + "/" + name;
                        if (lines.stream().anyMatch(l -> l.endsWith("| " + rel))) {
                            continue;
                        }
                        String title = firstHeading(file, name.substring(0, name.length() - 3));
                        lines.add("- " + kind + " | " + title + " | 已恢复 | " + rel);
                        fixed++;
                    }
                }
            }
            while (lines.size() > MAX_INDEX_LINES) {
                lines.remove(0);
            }
            Files.createDirectories(worldDir);
            Files.writeString(index, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        } catch (Throwable error) {
            DeepseekCompanionClient.LOGGER.warn("[XiaoD] memory rebuild failed", error);
        }
        return fixed;
    }

    /** 超过上限按索引最旧的淘汰（连同文件）。 */
    private static void evict(Path worldDir) {
        try {
            List<String> lines = readLines(worldDir.resolve("INDEX.md"));
            int total = 0;
            for (String kind : KINDS) {
                Path dir = worldDir.resolve(kind);
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> files = Files.list(dir)) {
                    total += (int) files.filter(p -> p.getFileName().toString().endsWith(".md")).count();
                }
            }
            boolean changed = false;
            while (total > MAX_FILES && !lines.isEmpty()) {
                String removed = lines.remove(0);
                changed = true;                int at = removed.lastIndexOf(" | ");
                if (at > 0) {
                    String rel = removed.substring(at + 3).strip();
                    Files.deleteIfExists(worldDir.resolve(rel));
                }
                total--;
            }
            // 删过文件就必须把缩过的索引写回去（以前这里 total<=MAX 时直接 return，
            // 索引里还留着已删文件的行）
            if (changed) {
                Files.writeString(worldDir.resolve("INDEX.md"), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // 淘汰失败不影响主流程
        }
    }

    // ------------------------------------------------------------------ 读

    public static List<String> indexTail(Path worldDir, int count) {
        List<String> lines = readLines(worldDir.resolve("INDEX.md"));
        List<String> out = new ArrayList<>();
        for (int i = lines.size() - 1; i >= 0 && out.size() < count; i--) {
            String line = lines.get(i).strip();
            if (!line.isEmpty()) {
                out.add(line);
            }
        }
        return out;
    }

    public static int count(Path worldDir) {
        int n = 0;
        for (String line : readLines(worldDir.resolve("INDEX.md"))) {
            if (line.startsWith("- ")) {
                n++;
            }
        }
        return n;
    }

    /** 关键词搜标题和正文，返回前 limit 条。 */
    public static List<Hit> search(Path worldDir, String keyword, int limit) {
        List<Hit> hits = new ArrayList<>();
        String needle = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            for (String line : indexTail(worldDir, limit)) {
                hits.add(parse(line, ""));
            }
            return hits;
        }
        List<String> lines = readLines(worldDir.resolve("INDEX.md"));
        for (int i = lines.size() - 1; i >= 0 && hits.size() < limit; i--) {
            String line = lines.get(i).strip();
            if (!line.startsWith("- ")) {
                continue;
            }
            Hit hit = parse(line, needle);
            if (hit != null) {
                hits.add(hit);
            }
        }
        existing:
        for (String kind : KINDS) {
            Path dir = worldDir.resolve(kind);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    String name = file.getFileName().toString();
                    if (!name.endsWith(".md")) {
                        continue;
                    }
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    if (!text.toLowerCase(Locale.ROOT).contains(needle)) {
                        continue;
                    }
                    String rel = kind + "/" + name;
                    boolean dup = false;
                    for (Hit hit : hits) {
                        if (hit.relPath().equals(rel)) {
                            dup = true;
                            break;
                        }
                    }
                    if (dup) {
                        continue;
                    }
                    if (hits.size() >= limit) {
                        break existing;
                    }
                    hits.add(new Hit(kind, firstHeading(file, name), rel, ""));
                }
            } catch (Throwable ignored) {
                // 单个文件读失败跳过
            }
        }
        return hits;
    }

    /** 从索引行里取标题段（{@code - kind | 标题 | 时间 | 路径}）；按首尾分隔符取，标题里有竖线也不串位。 */
    public static String titleOf(String indexLine) {
        if (indexLine == null) {
            return "";
        }
        String line = indexLine.strip();
        if (line.startsWith("- ")) {
            line = line.substring(2);
        }
        int first = line.indexOf(" | ");
        int last = line.lastIndexOf(" | ");
        if (first < 0 || last <= first) {
            return "";
        }
        String rest = line.substring(first + 3, last); // 标题 | 时间
        int mid = rest.lastIndexOf(" | ");
        return (mid >= 0 ? rest.substring(0, mid) : rest).strip();
    }

    private static Hit parse(String indexLine, String needle) {
        String line = indexLine.startsWith("- ") ? indexLine.substring(2).strip() : indexLine.strip();
        int first = line.indexOf(" | ");
        int last = line.lastIndexOf(" | ");
        if (first < 0 || last <= first) {
            return null;
        }
        String kind = line.substring(0, first).strip();
        String rel = line.substring(last + 3).strip();
        String rest = line.substring(first + 3, last); // 标题 | 时间
        int mid = rest.lastIndexOf(" | ");
        String title = (mid >= 0 ? rest.substring(0, mid) : rest).strip();
        if (rel.isEmpty()) {
            return null;
        }
        if (!needle.isEmpty()
                && !title.toLowerCase(Locale.ROOT).contains(needle)
                && !rel.toLowerCase(Locale.ROOT).contains(needle)) {
            return null;
        }
        return new Hit(kind, title, rel, indexLine);
    }

    public static String readFile(Path worldDir, String relPath, int maxLines) {
        try {
            String safe = relPath == null ? "" : relPath.replace('\\', '/').strip();
            if (safe.contains("..") || safe.startsWith("/") || safe.isBlank()) {
                return "路径不对：" + relPath;
            }
            Path file = worldDir.resolve(safe).normalize();
            if (!file.startsWith(worldDir.normalize()) || !Files.isRegularFile(file)) {
                return "没有这条记忆：" + relPath;
            }
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.size() > maxLines) {
                lines = new ArrayList<>(lines.subList(0, maxLines));
                lines.add("…（还有更多）");
            }
            return String.join("\n", lines);
        } catch (Throwable error) {
            return "读记忆失败：" + error.getMessage();
        }
    }

    // ------------------------------------------------------------------ 内部

    private static List<String> readLines(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return new ArrayList<>();
            }
            return new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (Throwable error) {
            return new ArrayList<>();
        }
    }

    private static String firstHeading(Path file, String fallback) {
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.startsWith("# ")) {
                    return line.substring(2).strip();
                }
            }
        } catch (Throwable ignored) {
            // 读不到就用文件名
        }
        return fallback;
    }

    /** 单行化 + 截断：模型写多行/超长都不该撑爆文件。 */
    private static String oneLine(String text, int max) {
        if (text == null) {
            return "";
        }
        String line = text.replaceAll("\\R+", " ").strip();
        return line.length() <= max ? line : line.substring(0, max);
    }
}
