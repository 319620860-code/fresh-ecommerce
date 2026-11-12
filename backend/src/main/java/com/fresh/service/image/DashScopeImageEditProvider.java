package com.fresh.service.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 云端图像编辑实现（可选，按 {@code image.provider=dashscope} 才加载）。
 *
 * <p>使用万相通用图像编辑 {@code wanx2.1-imageedit} 的 {@code description_edit} 指令编辑，
 * 输入透明底主体 PNG 的 Base64，保留主体并替换背景/修光色；文生图使用
 * {@code wanx2.1-t2i-turbo}。模型、function、能力开关全部从配置读取，不写死厂商能力。</p>
 *
 * <p>参考文档：
 * https://help.aliyun.com/zh/model-studio/wanx-image-edit-api-reference ；
 * https://help.aliyun.com/zh/model-studio/text-to-image-v2-api-reference</p>
 */
@Component
@ConditionalOnProperty(name = "image.provider", havingValue = "dashscope")
public class DashScopeImageEditProvider implements ImageEditProvider {

    private static final Logger log = LoggerFactory.getLogger(DashScopeImageEditProvider.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();

    @Value("${image.cloud.api-key:${DASHSCOPE_API_KEY:}}")
    private String apiKey;
    @Value("${image.cloud.api-base:https://dashscope.aliyuncs.com}")
    private String apiBase;
    @Value("${image.cloud.image-edit-model:wanx2.1-imageedit}")
    private String imageEditModel;
    @Value("${image.cloud.image-edit-function:description_edit}")
    private String imageEditFunction;
    @Value("${image.cloud.text-model:wanx2.1-t2i-turbo}")
    private String textModel;
    @Value("${image.cloud.capabilities:background}")
    private String capabilities;
    @Value("${image.cloud.strength:0.45}")
    private double strength;
    @Value("${image.cloud.timeout-ms:20000}")
    private long timeoutMs;
    @Value("${image.cloud.poll-interval-ms:1500}")
    private long pollIntervalMs;
    @Value("${image.cloud.poll-max-times:40}")
    private int pollMaxTimes;

    @Override
    public String id() {
        return "dashscope";
    }

    @Override
    public boolean available() {
        return StringUtils.hasText(apiKey);
    }

    @Override
    public boolean supports(Capability capability) {
        if (!available()) {
            return false;
        }
        Set<String> caps = capabilitySet();
        return switch (capability) {
            case REMOVE_SUBJECT -> caps.contains("matte");
            case REPLACE_BACKGROUND -> caps.contains("background");
            case CORRECT_LIGHT_COLOR -> caps.contains("color");
            case TEXT_TO_IMAGE -> caps.contains("text2image");
        };
    }

    @Override
    public byte[] removeSubject(byte[] input) {
        throw new UnsupportedOperationException("dashscope provider 不提供本地抠图，请由 local provider 完成");
    }

    @Override
    public byte[] replaceBackground(byte[] subjectPng, BackgroundSpec spec) throws Exception {
        String prompt = backgroundPrompt(spec);
        return imageEdit(subjectPng, prompt, strength);
    }

    @Override
    public byte[] correctLightColor(byte[] input) throws Exception {
        String prompt = "保持商品主体形状、纹理、颜色、文字和构图完全不变，仅做专业电商修图："
                + "侧上方柔光，提亮主体但保留高光细节，白平衡校正到5200-5600K，去除偏色，"
                + "柔和自然阴影，轻度锐化，不添加任何文字或水印";
        return imageEdit(input, prompt, Math.min(0.30, strength));
    }

    @Override
    public byte[] generateFromText(String prompt, String negativePrompt, String size) throws Exception {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", textModel);
        ObjectNode input = body.putObject("input");
        input.put("prompt", prompt);
        if (StringUtils.hasText(negativePrompt)) {
            input.put("negative_prompt", negativePrompt);
        }
        ObjectNode params = body.putObject("parameters");
        params.put("size", StringUtils.hasText(size) ? size : "1280*960");
        params.put("n", 1);
        params.put("prompt_extend", true);
        params.put("watermark", false);
        String taskId = submit("/api/v1/services/aigc/text2image/image-synthesis", body);
        String url = poll(taskId);
        return download(url);
    }

    // ------------------------------------------------------------------

    private byte[] imageEdit(byte[] input, String prompt, double editStrength) throws Exception {
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(input);
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", imageEditModel);
        ObjectNode in = body.putObject("input");
        in.put("function", imageEditFunction);
        in.put("prompt", prompt);
        in.put("base_image_url", dataUri);
        ObjectNode params = body.putObject("parameters");
        params.put("n", 1);
        params.put("strength", editStrength);
        params.put("watermark", false);
        String taskId = submit("/api/v1/services/aigc/image2image/image-synthesis", body);
        String url = poll(taskId);
        return download(url);
    }

    private String submit(String path, ObjectNode body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(apiBase + path))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("X-DashScope-Async", "enable")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode node = MAPPER.readTree(resp.body());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("DashScope 任务提交失败: " + errorOf(node, resp.statusCode()));
        }
        String taskId = node.path("output").path("task_id").asText("");
        if (!StringUtils.hasText(taskId)) {
            throw new IOException("DashScope 未返回 task_id: " + node);
        }
        log.info("DashScope 任务已提交 taskId={} model={}", taskId, body.path("model").asText());
        return taskId;
    }

    private String poll(String taskId) throws Exception {
        String path = "/api/v1/tasks/" + taskId;
        for (int i = 0; i < Math.max(1, pollMaxTimes); i++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(apiBase + path))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header("Authorization", "Bearer " + apiKey)
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode node = MAPPER.readTree(resp.body());
            String status = node.path("output").path("task_status").asText("");
            if ("SUCCEEDED".equals(status)) {
                JsonNode results = node.path("output").path("results");
                String url = results.isArray() && results.size() > 0
                        ? results.get(0).path("url").asText("") : "";
                if (!StringUtils.hasText(url)) {
                    throw new IOException("DashScope 任务成功但未返回图片 URL");
                }
                return url;
            }
            if ("FAILED".equals(status) || "CANCELED".equals(status) || "UNKNOWN".equals(status)) {
                throw new IOException("DashScope 任务失败: " + errorOf(node, resp.statusCode()));
            }
            Thread.sleep(Math.max(200, pollIntervalMs));
        }
        throw new IOException("DashScope 任务轮询超时 taskId=" + taskId);
    }

    private byte[] download(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(Math.max(timeoutMs, 30000)))
                .GET().build();
        HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("下载 DashScope 结果失败 HTTP " + resp.statusCode());
        }
        return resp.body();
    }

    private String backgroundPrompt(BackgroundSpec spec) {
        String mode = spec == null || spec.mode() == null ? "SCENE" : spec.mode().toUpperCase(Locale.ROOT);
        String base = "严格保持商品主体的形状、轮廓、颜色、纹理、文字和水珠细节不变，不增加或删除商品部件。";
        String tail = "商品居中，占画面约60%，四周留白均匀，侧上方柔光，柔和落地阴影从左上方落向右下方，"
                + "白平衡5200-5600K，真实商业摄影质感，不添加任何文字、价签、水印，禁止AI涂抹感。";
        return switch (mode) {
            case "WHITE" -> base + "将背景替换为纯白色，背景干净、无杂物、无渐变。" + tail;
            case "COLOR" -> base + "将背景替换为纯色" + (spec == null ? "#E7F0E2" : spec.color()) + "。" + tail;
            default -> base + "将商品放入真实生鲜使用场景：" + sceneOf(spec == null ? null : spec.templateKey())
                    + "，场景真实、有生活感，背景为暖中性色调（木色/亚麻/浅绿），不使用纯白背景。" + tail;
        };
    }

    private String sceneOf(String key) {
        if (key == null) {
            return "原木桌面或亚麻布面";
        }
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "produce" -> "铺着浅色亚麻布的原木台面，旁边有少量同类新鲜蔬果作为虚化背景";
            case "meat" -> "干净的不锈钢冷链操作台，背景有轻微冷雾和柔和侧光";
            case "seafood" -> "碎冰铺底的海鲜展示台，冷色调柔光，背景干净";
            case "dairy" -> "浅色木质厨房台面，背景干净温暖";
            case "noodle" -> "撒了薄粉的木质案板，背景有少量面粉质感";
            default -> "原木桌面或亚麻布面";
        };
    }

    private Set<String> capabilitySet() {
        Set<String> caps = new LinkedHashSet<>();
        if (StringUtils.hasText(capabilities)) {
            for (String s : capabilities.split(",")) {
                if (StringUtils.hasText(s)) {
                    caps.add(s.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return caps;
    }

    private static String errorOf(JsonNode node, int status) {
        String code = node.path("code").asText("");
        String message = node.path("message").asText("");
        return "HTTP " + status + (code.isEmpty() ? "" : " " + code) + (message.isEmpty() ? "" : " - " + message);
    }
}
