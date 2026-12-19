package io.github.xiaod.deepseekcompanion.chat;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.xiaod.deepseekcompanion.DeepseekCompanionClient;
import io.github.xiaod.deepseekcompanion.config.CompanionConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal DeepSeek (OpenAI-compatible) chat client. Runs off-thread; callers
 * hop back to the server thread themselves.
 */
public final class LlmClient {
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "xiaod-llm");
        t.setDaemon(true);
        return t;
    });
    /** 服务端不认 response_format 就置真，之后不再发，省一次 400 往返。 */
    private static boolean jsonModeTried;

    public record Msg(String role, String content) {
    }

    private LlmClient() {
    }

    public static CompletableFuture<String> complete(String system, List<Msg> history, String userText) {
        return complete(system, history, userText, 0);
    }

    /** {@code maxTokensOverride > 0} 用这次请求的独立预算（多步计划需要比闲聊大得多的输出预算）。 */
    public static CompletableFuture<String> complete(String system, List<Msg> history, String userText,
                                                     int maxTokensOverride) {
        CompanionConfig cfg = CompanionConfig.get();
        return CompletableFuture.supplyAsync(() -> {
            try {
                return call(cfg, system, history, userText, maxTokensOverride);
            } catch (Exception e) {
                DeepseekCompanionClient.LOGGER.warn("[XiaoD] LLM call failed: {}", e.toString());
                throw new RuntimeException(e);
            }
        }, POOL);
    }

    private record Outcome(String text, boolean truncated) {
    }

    private static String call(CompanionConfig cfg, String system, List<Msg> history, String userText,
                               int maxTokensOverride) throws Exception {
        int budget = maxTokensOverride > 0 ? maxTokensOverride : Math.max(1, cfg.maxTokens);
        for (int attempt = 0; attempt < 2; attempt++) {
            Outcome outcome = attemptCall(cfg, system, history, userText, budget);
            if (outcome.truncated() && attempt == 0) {
                int bigger = Math.min(4000, budget * 2);
                if (bigger > budget) {
                    DeepseekCompanionClient.LOGGER.info(
                            "[XiaoD] reply hit max_tokens={} (finish_reason=length), retrying with {}", budget, bigger);
                    budget = bigger;
                    continue;
                }
            }
            if (outcome.truncated()) {
                throw new IllegalStateException("回复被截断（finish_reason=length, max_tokens=" + budget + "）");
            }
            return outcome.text();
        }
        throw new IllegalStateException("unreachable");
    }

    private static Outcome attemptCall(CompanionConfig cfg, String system, List<Msg> history, String userText,
                                       int budget) throws Exception {
        String tokenParam = (cfg.maxTokensParam == null || cfg.maxTokensParam.isBlank())
                ? "max_tokens" : cfg.maxTokensParam.trim();
        JsonObject body = new JsonObject();
        body.addProperty("model", cfg.model);
        body.addProperty("temperature", cfg.temperature);
        body.addProperty(tokenParam, budget);
        body.addProperty("stream", false);
        // 只输出 JSON：让接口层兜住格式，模型瞎聊的概率低很多；不支持的服务端会在下面自动去掉
        if (!jsonModeTried) {
            JsonObject format = new JsonObject();
            format.addProperty("type", "json_object");
            body.add("response_format", format);
        }

        JsonArray messages = new JsonArray();
        messages.add(msg("system", system));
        if (history != null) {
            for (Msg m : history) {
                messages.add(msg(m.role(), m.content()));
            }
        }
        messages.add(msg("user", userText));
        body.add("messages", messages);

        long started = System.currentTimeMillis();
        HttpResponse<String> response = send(cfg, GSON.toJson(body));
        // 新模型只认 max_completion_tokens：400 时自动换一次参数名
        if (response.statusCode() == 400 && response.body().contains("max_completion_tokens")
                && !"max_completion_tokens".equals(tokenParam)) {
            body.remove(tokenParam);
            tokenParam = "max_completion_tokens";
            body.addProperty(tokenParam, budget);
            response = send(cfg, GSON.toJson(body));
        }
        // 服务端不认 response_format：记下来，去掉它重试一次，之后就不再发
        if (response.statusCode() == 400 && body.has("response_format")
                && response.body().contains("response_format")) {
            jsonModeTried = true;
            body.remove("response_format");
            DeepseekCompanionClient.LOGGER.info("[XiaoD] endpoint 不支持 response_format，改用纯提示约束");
            response = send(cfg, GSON.toJson(body));
        }
        // 先看状态码再解析：非 JSON 的错误页（502/503/网关限流）也能把真实状态带进日志
        if (response.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + response.statusCode() + ": " + errorMessage(response.body()));
        }
        JsonObject json;
        try {
            json = JsonParser.parseString(response.body()).getAsJsonObject();
        } catch (Exception bad) {
            throw new IllegalStateException("LLM 返回了非 JSON 响应: " + snippet(response.body()));
        }
        JsonArray choices = json.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) {
            throw new IllegalStateException("empty choices");
        }
        JsonObject choice = choices.get(0).getAsJsonObject();
        JsonObject message = choice.has("message") ? choice.getAsJsonObject("message") : null;
        String text = message == null ? null : contentOf(message);
        if (text == null && choice.has("text")) {
            text = choice.get("text").getAsString();
        }
        if (text == null) {
            throw new IllegalStateException("empty content");
        }
        DeepseekCompanionClient.LOGGER.info("[XiaoD] llm {} in {}ms{}", cfg.model,
                System.currentTimeMillis() - started, usage(json));
        String finish = choice.has("finish_reason") && !choice.get("finish_reason").isJsonNull()
                ? choice.get("finish_reason").getAsString() : "";
        return new Outcome(text.trim(), "length".equalsIgnoreCase(finish));
    }

    /** 从错误响应体里尽量取 message；不是 JSON 就退回截断后的原文。 */
    private static String errorMessage(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            if (json.has("error") && json.get("error").isJsonObject()) {
                JsonObject error = json.getAsJsonObject("error");
                if (error.has("message") && error.get("message").isJsonPrimitive()) {
                    return error.get("message").getAsString();
                }
            }
        } catch (Throwable ignored) {
            // 不是 JSON：用原文
        }
        return snippet(body);
    }

    private static String snippet(String body) {
        if (body == null) {
            return "";
        }
        String flat = body.replaceAll("\\s+", " ").strip();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }

    /** 记一下 token 用量：控制层调参时看这个最直接。 */
    private static String usage(JsonObject json) {
        try {
            if (!json.has("usage")) {
                return "";
            }
            JsonObject usage = json.getAsJsonObject("usage");
            int prompt = usage.has("prompt_tokens") ? usage.get("prompt_tokens").getAsInt() : 0;
            int completion = usage.has("completion_tokens") ? usage.get("completion_tokens").getAsInt() : 0;
            return "（token " + prompt + "+" + completion + "）";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 发请求：按配置挑认证头（Bearer 或自定义头）。 */
    private static HttpResponse<String> send(CompanionConfig cfg, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(cfg.chatEndpoint()))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(cfg.timeoutSeconds))
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        String header = (cfg.apiKeyHeader == null || cfg.apiKeyHeader.isBlank())
                ? "Authorization" : cfg.apiKeyHeader.trim();
        builder.header(header, cfg.usesBearerAuth() ? "Bearer " + cfg.apiKey : cfg.apiKey);
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** 内容可能是字符串，也可能是 [{type:text,text:...}] 数组（部分兼容实现这么返回）。 */
    private static String contentOf(JsonObject message) {
        if (!message.has("content")) {
            return null;
        }
        var content = message.get("content");
        if (content.isJsonNull()) {
            return message.has("refusal") ? message.get("refusal").getAsString() : null;
        }
        if (content.isJsonPrimitive()) {
            return content.getAsString();
        }
        if (content.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (var part : content.getAsJsonArray()) {
                if (!part.isJsonObject()) {
                    continue;
                }
                JsonObject o = part.getAsJsonObject();
                if (o.has("text") && o.get("text").isJsonPrimitive()) {
                    sb.append(o.get("text").getAsString());
                }
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        return null;
    }

    private static JsonObject msg(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content);
        return o;
    }

    /** Trim the rolling history so we never blow the context window. */
    public static List<Msg> trim(List<Msg> history, int maxMessages) {
        if (history == null || history.size() <= maxMessages) {
            return history == null ? new ArrayList<>() : history;
        }
        return new ArrayList<>(history.subList(history.size() - maxMessages, history.size()));
    }
}
