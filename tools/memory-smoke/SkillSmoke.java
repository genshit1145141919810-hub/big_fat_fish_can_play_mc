import io.github.xiaod.deepseekcompanion.bot.BotAction;
import io.github.xiaod.deepseekcompanion.bot.Plan;
import io.github.xiaod.deepseekcompanion.bot.SkillBook;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 离线冒烟：技能库的存取/命中/叠加使用次数/删除/坏数据回退/世界维度前提。不碰游戏。 */
public class SkillSmoke {
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("bfskill");
        Path file = tmp.resolve("skills.txt");
        String w1 = "sp_1_2_3";
        String ow = "minecraft:overworld";

        List<Plan.Step> steps = List.of(
                new Plan.Step(BotAction.MINE, "coal_ore"),
                new Plan.Step(BotAction.MINE, "deepslate_coal_ore"),
                new Plan.Step(BotAction.COME, ""));
        boolean ok = SkillBook.remember(file, "挖点煤回来", steps, w1, ow);
        System.out.println("remember = " + ok + " fileExists = " + Files.exists(file));
        System.out.println("file:\n" + Files.readString(file));

        SkillBook.Skill hit = SkillBook.find(file, "  挖点煤回来 ", w1, ow);
        System.out.println("find = " + (hit == null ? "null" : hit.describe() + " (uses=" + hit.uses()
                + ", world=" + hit.worldKey() + ", dim=" + hit.dimension() + ")"));
        if (hit == null || hit.steps().size() != 3) {
            throw new IllegalStateException("skill lookup failed");
        }
        // 前提：换世界 / 换维度都不能直接复用
        if (SkillBook.find(file, "挖点煤回来", "sp_9_9_9", ow) != null) {
            throw new IllegalStateException("world precondition not enforced");
        }
        if (SkillBook.find(file, "挖点煤回来", w1, "minecraft:the_nether") != null) {
            throw new IllegalStateException("dimension precondition not enforced");
        }
        System.out.println("precondition checks = ok");

        SkillBook.remember(file, "挖点煤回来", steps, w1, ow);
        System.out.println("uses after 2nd save = " + SkillBook.find(file, "挖点煤回来", w1, ow).uses());
        System.out.println("all = " + SkillBook.all(file).size());

        // 换目标再存一条（旧接口：无前提 = 不限）
        SkillBook.remember(file, "砍树", List.of(new Plan.Step(BotAction.CHOP, "")));
        System.out.println("all after new goal = " + SkillBook.all(file).size());
        System.out.println("legacy find = " + (SkillBook.find(file, "砍树") != null));

        // 手改坏的数据：find 应该找不到（坏行被跳过），不影响好行
        Files.writeString(file, Files.readString(file) + "坏技能\tnot_a_real_action|;;x\n");
        System.out.println("find bad = " + SkillBook.find(file, "坏技能"));
        System.out.println("still good = " + (SkillBook.find(file, "砍树") != null));

        System.out.println("forget = " + SkillBook.forget(file, "砍树") + ", left = " + SkillBook.all(file).size());

        // 合成参数的拆分/计数是纯函数，可以离线验
        String[] crafts = {"torch", "torch x16", "torch 16", "torch x 16"};
        for (String c : crafts) {
            System.out.println("craft '" + c + "' -> item=" + io.github.xiaod.deepseekcompanion.bot.ActionValidator.craftItemId(c)
                    + " count=" + io.github.xiaod.deepseekcompanion.bot.ActionValidator.craftCount(c));
        }
        if (io.github.xiaod.deepseekcompanion.bot.ActionValidator.craftCount("torch x16") != 16) {
            throw new IllegalStateException("craftCount broken");
        }
        System.out.println("SMOKE OK");
    }
}
