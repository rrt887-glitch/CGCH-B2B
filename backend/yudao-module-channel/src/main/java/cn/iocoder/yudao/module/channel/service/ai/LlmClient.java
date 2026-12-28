package cn.iocoder.yudao.module.channel.service.ai;

import cn.hutool.core.util.StrUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * OpenAI 兼容的 Chat Completions 客户端。DeepSeek、通义千问（兼容模式）、Kimi、智谱、OpenAI 等都支持这种调用方式。
 */
public final class LlmClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    private LlmClient() {
    }

    public record Message(String role, String content) {
        public static Message system(String c) {
            return new Message("system", c);
        }

        public static Message user(String c) {
            return new Message("user", c);
        }

        public static Message assistant(String c) {
            return new Message("assistant", c);
        }
    }

    public record Result(String content, int promptTokens, int completionTokens) {
    }

    public static class LlmException extends RuntimeException {
        public LlmException(String message) {
            super(message);
        }
    }

    public record Embeddings(List<float[]> vectors, int tokens) {
    }

    /** OpenAI 兼容的 /embeddings，按输入顺序返回向量 */
    public static Embeddings embed(String baseUrl, String apiKey, String model, List<String> inputs) {
        if (StrUtil.hasBlank(baseUrl, apiKey, model)) {
            throw new LlmException("请先填写大模型接口地址、API Key 和向量模型名称");
        }
        try {
            ObjectNode body = JSON.createObjectNode();
            body.put("model", model);
            ArrayNode arr = body.putArray("input");
            inputs.forEach(arr::add);
            String url = StrUtil.removeSuffix(baseUrl.trim(), "/") + "/embeddings";
            HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(60))
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode json = StrUtil.isBlank(resp.body()) ? JSON.createObjectNode() : JSON.readTree(resp.body());
            if (resp.statusCode() >= 300 || json.has("error")) {
                JsonNode err = json.path("error");
                String msg = err.isTextual() ? err.asText() : err.path("message").asText("HTTP " + resp.statusCode());
                ChannelAiHealthTracker.recordHttpFailure(resp.statusCode(), msg, baseUrl);
                throw new LlmException("向量模型调用失败：" + msg);
            }
            float[][] out = new float[inputs.size()][];
            int i = 0;
            for (JsonNode d : json.path("data")) {
                int idx = d.has("index") ? d.path("index").asInt() : i;
                JsonNode e = d.path("embedding");
                float[] v = new float[e.size()];
                for (int j = 0; j < v.length; j++) {
                    v[j] = (float) e.get(j).asDouble();
                }
                if (idx >= 0 && idx < out.length) {
                    out[idx] = v;
                }
                i++;
            }
            for (float[] v : out) {
                if (v == null || v.length == 0) {
                    throw new LlmException("向量模型返回的数据不完整");
                }
            }
            ChannelAiHealthTracker.recordSuccess();
            JsonNode usage = json.path("usage");
            return new Embeddings(java.util.Arrays.asList(out), usage.path("total_tokens").asInt(usage.path("prompt_tokens").asInt(0)));
        } catch (LlmException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("请求被中断");
        } catch (Exception e) {
            throw new LlmException("无法连接向量模型接口：" + StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    /** 支持工具调用的一轮请求结果：content 为最终回答；toolCalls 非空表示模型要求调用工具 */
    public record ToolTurn(JsonNode assistantMessage, String content, List<JsonNode> toolCalls, int promptTokens, int completionTokens) {
    }

    /**
     * OpenAI 兼容的工具调用（function calling）。messages 为原始消息数组（含 tool 消息），tools 为工具定义。
     */
    public static ToolTurn chatWithTools(String baseUrl, String apiKey, String model, ArrayNode messages, ArrayNode tools, double temperature) {
        if (StrUtil.hasBlank(baseUrl, apiKey, model)) {
            throw new LlmException("请先在数字员工设置中填写大模型接口地址、API Key 和模型名称");
        }
        try {
            ObjectNode body = JSON.createObjectNode();
            body.put("model", model);
            body.put("temperature", temperature);
            body.put("stream", false);
            body.set("messages", messages);
            if (tools != null && !tools.isEmpty()) {
                body.set("tools", tools);
                body.put("tool_choice", "auto");
            }
            String url = StrUtil.removeSuffix(baseUrl.trim(), "/") + "/chat/completions";
            HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(90))
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode json = StrUtil.isBlank(resp.body()) ? JSON.createObjectNode() : JSON.readTree(resp.body());
            if (resp.statusCode() >= 300 || json.has("error")) {
                JsonNode err = json.path("error");
                String msg = err.isTextual() ? err.asText() : err.path("message").asText("HTTP " + resp.statusCode());
                ChannelAiHealthTracker.recordHttpFailure(resp.statusCode(), msg, baseUrl);
                throw new LlmException("大模型调用失败：" + msg);
            }
            JsonNode msg = json.path("choices").path(0).path("message");
            List<JsonNode> calls = new java.util.ArrayList<>();
            msg.path("tool_calls").forEach(calls::add);
            String content = msg.path("content").isTextual() ? msg.path("content").asText("") : "";
            if (calls.isEmpty() && StrUtil.isBlank(content)) {
                throw new LlmException("大模型没有返回内容");
            }
            ChannelAiHealthTracker.recordSuccess();
            JsonNode usage = json.path("usage");
            return new ToolTurn(msg, content.trim(), calls, usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0));
        } catch (LlmException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("请求被中断");
        } catch (Exception e) {
            throw new LlmException("无法连接大模型接口：" + StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    public static Result chat(String baseUrl, String apiKey, String model, List<Message> messages, double temperature) {
        return chat(baseUrl, apiKey, model, messages, temperature, false);
    }

    /**
     * 强制 JSON 输出模式（response_format = json_object）。
     * 若上游模型/代理不支持 response_format（返回 400/422），自动降级为普通对话重试一次。
     * 超时 90s、网络超时不重试（保持同步接口在前端/网关超时以内）。
     */
    public static Result chatJson(String baseUrl, String apiKey, String model, List<Message> messages, double temperature) {
        return chat(baseUrl, apiKey, model, messages, temperature, true);
    }

    /**
     * 长时间推理专用（全网背调等异步后台任务）：150s 超时；网络超时/断连时再给一次机会（最坏约 5 分钟）。
     * 不要用于同步 HTTP 接口（会超过前端/网关超时）。
     */
    public static Result chatJsonLong(String baseUrl, String apiKey, String model, List<Message> messages, double temperature) {
        return chatWithRetry(baseUrl, apiKey, model, messages, temperature, true, 0, 150, true);
    }

    private static Result chat(String baseUrl, String apiKey, String model, List<Message> messages, double temperature, boolean jsonMode) {
        return chatWithRetry(baseUrl, apiKey, model, messages, temperature, jsonMode, 0, 90, false);
    }

    private static Result chatWithRetry(String baseUrl, String apiKey, String model, List<Message> messages,
                                        double temperature, boolean jsonMode, int attempt,
                                        int timeoutSeconds, boolean retryOnTimeout) {
        if (StrUtil.hasBlank(baseUrl, apiKey, model)) {
            throw new LlmException("请先在数字员工设置中填写大模型接口地址、API Key 和模型名称");
        }
        try {
            ObjectNode body = JSON.createObjectNode();
            body.put("model", model);
            body.put("temperature", temperature);
            body.put("stream", false);
            if (jsonMode) {
                body.putObject("response_format").put("type", "json_object");
            }
            ArrayNode arr = body.putArray("messages");
            messages.forEach(m -> arr.addObject().put("role", m.role()).put("content", m.content()));
            String url = StrUtil.removeSuffix(baseUrl.trim(), "/") + "/chat/completions";
            Duration timeout = Duration.ofSeconds(timeoutSeconds);
            HttpResponse<String> resp = HTTP.send(HttpRequest.newBuilder(URI.create(url))
                            .timeout(timeout)
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode json = StrUtil.isBlank(resp.body()) ? JSON.createObjectNode() : JSON.readTree(resp.body());
            if (resp.statusCode() >= 300 || json.has("error")) {
                int sc = resp.statusCode();
                if (jsonMode && (sc == 400 || sc == 422
                        || StrUtil.containsAnyIgnoreCase(resp.body(), "response_format", "json_object"))) {
                    return chatWithRetry(baseUrl, apiKey, model, messages, temperature, false, attempt,
                            timeoutSeconds, retryOnTimeout);
                }
                if (attempt == 0 && (sc == 429 || sc == 502 || sc == 503 || sc == 504)) {
                    Thread.sleep(1500);
                    return chatWithRetry(baseUrl, apiKey, model, messages, temperature, jsonMode, 1,
                            timeoutSeconds, retryOnTimeout);
                }
                JsonNode err = json.path("error");
                String msg = err.isTextual() ? err.asText() : err.path("message").asText("HTTP " + sc);
                ChannelAiHealthTracker.recordHttpFailure(sc, msg, baseUrl);
                throw new LlmException("大模型调用失败(HTTP " + sc + ")：" + msg);
            }
            String content = json.path("choices").path(0).path("message").path("content").asText("");
            if (StrUtil.isBlank(content)) {
                throw new LlmException("大模型没有返回内容");
            }
            ChannelAiHealthTracker.recordSuccess();
            JsonNode usage = json.path("usage");
            return new Result(content.trim(), usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0));
        } catch (LlmException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("请求被中断");
        } catch (java.io.IOException e) {
            if (retryOnTimeout && attempt == 0) {
                try {
                    Thread.sleep(1200);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new LlmException("请求被中断");
                }
                return chatWithRetry(baseUrl, apiKey, model, messages, temperature, jsonMode, 1,
                        timeoutSeconds, retryOnTimeout);
            }
            throw new LlmException("无法连接大模型接口：" + StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()));
        } catch (Exception e) {
            throw new LlmException("无法连接大模型接口：" + StrUtil.blankToDefault(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

}
