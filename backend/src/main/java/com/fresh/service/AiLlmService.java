package com.fresh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实大模型问答（智谱 GLM，OpenAI 兼容 chat/completions）。
 *
 * <p>未配置 Key、超时、限流或任何异常都返回 null，由 {@link AiAssistantService}
 * 回退到内置规则口径，保证问答接口永远可用且不把成本风险暴露给前端。</p>
 */
@Service
public class AiLlmService {

    private static final Logger log = LoggerFactory.getLogger(AiLlmService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int USER_LIMIT = 20;
    private static final long USER_WINDOW_MS = 60_000;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final Map<Long, Deque<Long>> userCalls = new ConcurrentHashMap<>();

    @Value("${ai.api-key:}")
    private String apiKey;
    @Value("${ai.api-base:https://open.bigmodel.cn/api/paas/v4}")
    private String apiBase;
    @Value("${ai.model:glm-4-flash}")
    private String model;
    @Value("${ai.timeout-ms:8000}")
    private long timeoutMs;
    @Value("${ai.enabled:true}")
    private boolean enabled;

    public boolean enabled() {
        return enabled && StringUtils.hasText(resolveKey());
    }

    /**
     * @return 模型回答；未启用/超频/失败时返回 null
     */
    public String answer(Long userId, String systemPrompt, String userPrompt) {
        if (!enabled() || userId == null) {
            return null;
        }
        if (!allow(userId)) {
            log.info("AI 问答触发用户级频控，回退规则回答: userId={}", userId);
            return null;
        }
        try {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("model", model);
            body.put("temperature", 0.2);
            body.put("max_tokens", 400);
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", systemPrompt);
            messages.addObject().put("role", "user").put("content", userPrompt);

            HttpRequest req = HttpRequest.newBuilder(URI.create(apiBase.replaceAll("/+$", "") + "/chat/completions"))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + resolveKey())
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                log.warn("AI 模型调用失败: HTTP {}", resp.statusCode());
                return null;
            }
            JsonNode root = MAPPER.readTree(resp.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("").trim();
            if (content.isEmpty()) {
                return null;
            }
            return content.length() > 500 ? content.substring(0, 500) : content;
        } catch (Exception e) {
            log.warn("AI 模型调用异常，回退规则回答: {}", e.getMessage());
            return null;
        }
    }

    private boolean allow(Long userId) {
        long now = System.currentTimeMillis();
        Deque<Long> window = userCalls.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && window.peekFirst() < now - USER_WINDOW_MS) {
                window.pollFirst();
            }
            if (window.size() >= USER_LIMIT) {
                return false;
            }
            window.addLast(now);
            return true;
        }
    }

    private String resolveKey() {
        if (StringUtils.hasText(apiKey)) {
            return apiKey;
        }
        // Spring @Value 不会把环境变量 AI_API_KEY 松散绑定成 ai.api-key（下划线/横杠差异），
        // 因此显式从环境变量读取，保证本地 / 双击入口 / 线上 runtime.env 三处约定名一致生效。
        String env = System.getenv("AI_API_KEY");
        if (StringUtils.hasText(env)) {
            return env;
        }
        String zhipu = System.getenv("ZHIPU_API_KEY");
        return zhipu == null ? "" : zhipu;
    }
}
