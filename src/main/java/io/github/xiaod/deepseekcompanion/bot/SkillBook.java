package io.github.xiaod.deepseekcompanion.bot;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 技能库：把"成功跑完的多步计划"按目标存下来，下次同样的目标直接照做，不再问模型。
 *
 * <p>存成一行一个技能：{@code 目标\t动作1|参数1;;动作2|参数2}。纯文本、人可读，
 * 读了目标也能手改。纯粹的文件操作，不碰游戏，可以离线冒烟。</p>
 *
 * <p>失败会清掉对应技能（{@link #forget}），下次重新问模型。</p>
 */
public final class SkillBook {
    /** 一个目标最多存几行；超了按最旧淘汰。 */
    private static final int MAX_SKILLS = 80;

    public record Skill(String goal, List<Plan.Step> steps, int uses, long updatedAt,
                        String worldKey, String dimension) {
        public String describe() {
            StringBuilder sb = new StringBuilder(goal).append(" → ");
            for (int i = 0; i < steps.size(); i++) {
                if (i > 0) {
                    sb.append("、");
                }
                sb.append(steps.get(i));
            }
            return sb.toString();
        }
    }

    private SkillBook() {
    }

    /** 把目标归一化成查表用的 key（去空白、小写、压空格）。 */
    public static String key(String goal) {
        if (goal == null) {
            return "";
        }
        return goal.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    public static List<Skill> all(Path file) {
        List<Skill> out = new ArrayList<>();
        for (String line : readLines(file)) {
            Skill skill = parse(line);
            if (skill != null) {
                out.add(skill);
            }
        }
        return out;
    }

    /** 找不到返回 null（不校验世界/维度——给旧调用方和冒烟用）。 */
    public static Skill find(Path file, String goal) {
        return find(file, goal, null, null);
    }

    /**
     * 在当前世界/维度里找可用技能：技能记录了它当初是在哪个世界/维度跑通的，
     * 换了世界或维度（比如主世界→下界）就不直接复用，交给模型重新规划。
     * 旧格式技能没记前提（空），视为不限。
     */
    public static Skill find(Path file, String goal, String worldKey, String dimension) {
        String key = key(goal);
        if (key.isEmpty()) {
            return null;
        }
        for (String line : readLines(file)) {
            Skill skill = parse(line);
            if (skill != null && key(skill.goal()).equals(key) && fits(skill, worldKey, dimension)) {
                return skill;
            }
        }
        return null;
    }

    private static boolean fits(Skill skill, String worldKey, String dimension) {
        if (skill.worldKey() != null && !skill.worldKey().isEmpty()
                && (worldKey == null || !worldKey.equals(skill.worldKey()))) {
            return false;
        }
        if (skill.dimension() != null && !skill.dimension().isEmpty()
                && (dimension == null || !dimension.equals(skill.dimension()))) {
            return false;
        }
        return true;
    }

    /** 存/更新一个技能（uses+1），不记录世界/维度前提（旧接口）。 */
    public static boolean remember(Path file, String goal, List<Plan.Step> steps) {
        return remember(file, goal, steps, "", "");
    }

    /** 存/更新一个技能（uses+1）。成功返回 true。 */
    public static boolean remember(Path file, String goal, List<Plan.Step> steps,
                                   String worldKey, String dimension) {
        if (goal == null || goal.isBlank() || steps == null || steps.isEmpty()) {
            return false;
        }
        try {
            List<String> lines = readLines(file);
            String target = escape(goal.strip());
            String payload = encodeSteps(steps);
            if (payload.isEmpty()) {
                return false;
            }
            String tail = "\t" + escape(worldKey == null ? "" : worldKey) + "\t" + escape(dimension == null ? "" : dimension);
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                Skill skill = parse(lines.get(i));
                if (skill != null && key(skill.goal()).equals(key(goal))) {
                    lines.set(i, target + "\t" + payload + "\t" + (skill.uses() + 1) + "\t"
                            + System.currentTimeMillis() + tail);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                lines.add(target + "\t" + payload + "\t1\t" + System.currentTimeMillis() + tail);
            }
            while (lines.size() > MAX_SKILLS) {
                lines.remove(0);
            }
            Files.createDirectories(file.getParent());
            Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            return true;
        } catch (Throwable error) {
            return false;
        }
    }

    public static boolean forget(Path file, String goal) {
        String key = key(goal);
        if (key.isEmpty()) {
            return false;
        }
        try {
            List<String> lines = readLines(file);
            boolean removed = lines.removeIf(line -> {
                Skill skill = parse(line);
                return skill != null && key(skill.goal()).equals(key);
            });
            if (removed) {
                Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
            }
            return removed;
        } catch (Throwable error) {
            return false;
        }
    }

    public static List<Plan.Step> decodeSteps(String payload) {
        List<Plan.Step> steps = new ArrayList<>();
        if (payload == null || payload.isBlank()) {
            return steps;
        }
        for (String part : payload.split(";;")) {
            int bar = part.indexOf('|');
            String act = bar < 0 ? part : part.substring(0, bar);
            String arg = bar < 0 ? "" : part.substring(bar + 1);
            BotAction action = BotAction.byId(act);
            if (action == null || action.isQuery() || action == BotAction.IDLE) {
                return List.of(); // 库里有一条烂的，整条技能不用
            }
            if (!shapeOk(action, arg)) {
                return List.of();
            }
            steps.add(new Plan.Step(action, arg == null ? "" : arg.strip()));
        }
        return steps;
    }

    /**
     * 轻量形状校验（不查注册表）：技能文件是我们自己写的，这里只挡住"手改坏了"的明显垃圾，
     * 真正执行时还有各控制器自己的检查。这样技能库可以脱离 Minecraft 单独冒烟。
     */
    private static boolean shapeOk(BotAction action, String arg) {
        String value = arg == null ? "" : arg.strip();
        return switch (action.argKind()) {
            case NONE -> true;
            case POS -> value.matches("-?\\d{1,9} -?\\d{1,4} -?\\d{1,9}");
            case BLOCKS -> value.matches("[a-z0-9_:,]{1,64}");
            case ITEM -> value.matches("[a-z0-9_:]{1,64}( x\\d{1,3})?");
            case ITEMS -> value.isEmpty() || value.matches("[a-z0-9_:,]{1,200}");
            case ENTITY -> value.isEmpty() || value.matches("[a-z0-9_:]{1,48}");
            case STRING, NOTE -> value.length() <= 400;
        };
    }

    private static String encodeSteps(List<Plan.Step> steps) {
        StringBuilder sb = new StringBuilder();
        for (Plan.Step step : steps) {
            if (step.action() == null || step.action().isQuery() || step.action() == BotAction.IDLE) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(";;");
            }
            sb.append(step.action().id()).append('|').append(escape(step.arg() == null ? "" : step.arg()));
        }
        return sb.toString();
    }

    private static Skill parse(String line) {
        if (line == null || line.isBlank() || line.startsWith("#")) {
            return null;
        }
        String[] parts = line.split("\t", -1);
        if (parts.length < 2) {
            return null;
        }
        List<Plan.Step> steps = decodeSteps(parts[1]);
        if (steps.isEmpty()) {
            return null;
        }
        int uses = 1;
        long updated = 0L;
        try {
            if (parts.length >= 3) {
                uses = Math.max(1, Integer.parseInt(parts[2].strip()));
            }
            if (parts.length >= 4) {
                updated = Long.parseLong(parts[3].strip());
            }
        } catch (NumberFormatException ignored) {
            // 用了默认值
        }
        String worldKey = parts.length >= 5 ? parts[4].strip() : "";
        String dim = parts.length >= 6 ? parts[5].strip() : "";
        return new Skill(unescape(parts[0]), steps, uses, updated, worldKey, dim);
    }

    private static String escape(String text) {
        return text == null ? "" : text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').strip();
    }

    private static String unescape(String text) {
        return text == null ? "" : text.strip();
    }

    private static List<String> readLines(Path file) {
        try {
            if (file == null || !Files.isRegularFile(file)) {
                return new ArrayList<>();
            }
            return new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
        } catch (Throwable error) {
            return new ArrayList<>();
        }
    }
}
