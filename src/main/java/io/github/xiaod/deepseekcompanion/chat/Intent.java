package io.github.xiaod.deepseekcompanion.chat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.xiaod.deepseekcompanion.bot.ActionValidator;
import io.github.xiaod.deepseekcompanion.bot.BotAction;

import java.util.Locale;

/**
 * A validated decision. {@code action} is null when the bot only talks.
 * Instances can only be produced through {@link #parse(String)} or
 * {@link #keyword(String)}, both of which validate every field against the
 * game registry and the closed action enum.
 */
public record Intent(String say, BotAction action, String arg, String pluginAction) {

    public Intent(String say, BotAction action, String arg) {
        this(say, action, arg, null);
    }

    public static Intent sayOnly(String say) {
        return new Intent(ActionValidator.sanitizeSay(say), null, "");
    }

    /**
     * Strict parser for model output. Throws when the model invents an action
     * or passes an argument the game registry does not know.
     */
    public static Intent parse(String raw) throws ActionValidator.FormatException {
        if (raw == null || raw.isBlank()) {
            return sayOnly("");
        }
        String cleaned = raw.strip();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            // Prose reply: allowed, but it can never carry an action.
            return sayOnly(cleaned);
        }
        JsonObject obj;
        try {
            obj = JsonParser.parseString(cleaned.substring(start, end + 1)).getAsJsonObject();
        } catch (Exception e) {
            // 看起来像 JSON（有花括号）但坏了/被截断：按格式错误处理，让上层纠错；
            // 以前这里退回 sayOnly 把半截 JSON 当聊天内容原样说出来
            throw new ActionValidator.FormatException("回复的 JSON 解析失败");
        }
        String say = text(obj, "say");
        String actRaw = text(obj, "act");
        if (actRaw.isBlank()) {
            actRaw = "idle";
        }
        String argRaw = text(obj, "arg");

        String act = actRaw.strip().toLowerCase(Locale.ROOT);
        if (act.isEmpty() || act.equals("none") || act.equals("null")) {
            return new Intent(ActionValidator.sanitizeSay(say), null, "");
        }
        BotAction action = BotAction.byId(act);
        if (action == null) {
            io.github.xiaod.deepseekcompanion.api.ActionProvider provider =
                    io.github.xiaod.deepseekcompanion.bot.ActionRegistry.find(act);
            if (provider == null) {
                throw new ActionValidator.FormatException("未知动作: " + actRaw);
            }
            String validated;
            try {
                validated = provider.validate(argRaw);
            } catch (IllegalArgumentException bad) {
                throw new ActionValidator.FormatException(bad.getMessage());
            }
            return new Intent(ActionValidator.sanitizeSay(say), null, validated, provider.id());
        }
        String arg = ActionValidator.validateArg(action, argRaw);
        return new Intent(ActionValidator.sanitizeSay(say), action, arg);
    }

    /**
     * No-API-key / network-failure fallback. Uses the same closed action
     * vocabulary as the model, so behaviour stays consistent.
     */
    public static Intent keyword(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT).strip();
        // 否定语义先拦：不然"不要挖铁"会被下面的"挖"命中，反而去挖铁
        if (containsAny(t, "不要挖", "别挖", "不用挖", "不要砍", "别砍", "不要打", "别打", "别去挖", "不要过来")) {
            return new Intent(pick(t, "好，不动手了。", "行，听你的。"), BotAction.STOP, "");
        }
        if (containsAny(t, "跟我", "过来", "来这", "跟上", "follow me", "come here") || containsWord(t, "come")) {
            return new Intent(pick(t, "来了来了。", "跟上了，你慢点。", "别跑那么快啊。"), BotAction.FOLLOW, "");
        }
        if (containsAny(t, "别动", "等着", "停下", "待着", "stay", "wait") || containsWord(t, "stop")) {
            return new Intent(pick(t, "行，我在这儿等着。", "好，原地待命。"), BotAction.STOP, "");
        }
        if (containsAny(t, "砍树", "木头", "chop", "wood", "tree")) {
            return new Intent(pick(t, "砍树去了，等我把这一片清干净。"), BotAction.CHOP, "");
        }
        if (containsAny(t, "挖", "矿", "煤", "铁", "金", "钻石", "mine", "dig", "ore")) {
            return new Intent(pick(t, "行，我找个矿点。", "开挖，你先自己玩会儿。"), BotAction.MINE, blockFor(t));
        }
        if (containsAny(t, "吃", "饿", "eat", "hungry", "food")) {
            return new Intent(pick(t, "我也吃点，别饿死了。"), BotAction.EAT, "");
        }
        if (containsAny(t, "打", "怪", "保护", "救我", "fight", "help", "guard")) {
            return new Intent(pick(t, "来了，交给我。", "别怕，我顶上。"), BotAction.FIGHT, "");
        }
        return sayOnly("");
    }

    /** 英文按整词匹配：come 不该命中 welcome/become。 */
    private static boolean containsWord(String text, String word) {
        return java.util.regex.Pattern.compile("(?<![a-z])" + java.util.regex.Pattern.quote(word) + "(?![a-z])")
                .matcher(text).find();
    }

    /** 只取字符串/数字/布尔；模型偶尔把字段写成对象或数组，不能被它带崩。 */
    private static String text(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return "";
        }
        var element = obj.get(key);
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return "";
        }
        try {
            return element.getAsString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean containsAny(String text, String... needles) {
        for (String n : needles) {
            if (text.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private static String pick(String seed, String... options) {
        return options[Math.abs(seed.hashCode()) % options.length];
    }

    /** Maps loose player words ("钻石", "diamond") to a real block id. */
    public static String blockFor(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (t.contains("钻石") || t.contains("diamond")) {
            return "diamond_ore";
        }
        if (t.contains("铁") || t.contains("iron")) {
            return "iron_ore";
        }
        if (t.contains("金") || t.contains("gold")) {
            return "gold_ore";
        }
        if (t.contains("煤") || t.contains("coal")) {
            return "coal_ore";
        }
        if (t.contains("铜") || t.contains("copper")) {
            return "copper_ore";
        }
        if (t.contains("红石") || t.contains("redstone")) {
            return "redstone_ore";
        }
        if (t.contains("青金") || t.contains("lapis")) {
            return "lapis_ore";
        }
        if (t.contains("绿宝石") || t.contains("emerald")) {
            return "emerald_ore";
        }
        return "iron_ore";
    }
}
