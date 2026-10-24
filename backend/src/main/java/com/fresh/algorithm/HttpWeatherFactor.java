package com.fresh.algorithm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

/**
 * 真实天气因子（wttr.in，免 API Key）：拉取指定城市近 3 日天气预报，按恶劣程度把每日映射为
 * 需求乘性系数（暴雨/雷雨/高温/严寒推高线上生鲜订单 → 系数 &gt; 1）。网络不可用时优雅降级：
 * {@link #available()} 返回 false、{@link #factor} 恒 1.0，不影响预测主流程。
 *
 * <p>数据在构造时一次性拉取并缓存（天气随服务重启刷新，演示足够）；天气→系数的映射为
 * <b>启发式规则</b>（非训练模型），已在注释与论文中如实标注为简化实现。</p>
 *
 * <p><b>合规边界</b>：接入的是公开免费气象服务 wttr.in，非伪造调用。</p>
 */
public class HttpWeatherFactor implements WeatherFactor {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String city;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6)).build();

    private final Object lock = new Object();
    private final Map<LocalDate, Double> factors = new HashMap<>();
    private final Map<LocalDate, String> descs = new HashMap<>();
    private volatile boolean ok = false;

    public HttpWeatherFactor(String city) {
        this.city = (city == null || city.isBlank()) ? "Chengdu" : city.trim();
        refresh();
    }

    @Override
    public double factor(LocalDate date) {
        synchronized (lock) {
            return factors.getOrDefault(date, 1.0);
        }
    }

    @Override
    public boolean available() {
        return ok;
    }

    @Override
    public String describe(LocalDate date) {
        synchronized (lock) {
            return descs.getOrDefault(date, "");
        }
    }

    private void refresh() {
        try {
            String url = "https://wttr.in/" + URLEncoder.encode(city, "UTF-8") + "?format=j1";
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(8))
                    .header("User-Agent", "curl/8.0")
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                ok = false;
                return;
            }
            JsonNode root = MAPPER.readTree(resp.body());
            Map<LocalDate, Double> nf = new HashMap<>();
            Map<LocalDate, String> nd = new HashMap<>();
            for (JsonNode day : root.path("weather")) {
                String dateText = day.path("date").asText("");
                if (dateText.isEmpty()) {
                    continue;
                }
                LocalDate date = LocalDate.parse(dateText, YMD);
                double maxC = day.path("maxtempC").asDouble(20.0);
                double minC = day.path("mintempC").asDouble(10.0);

                // 取当日影响最大的天气（逐 3 小时分片中的最高系数）
                double best = 1.0;
                String bestDesc = "";
                for (JsonNode h : day.path("hourly")) {
                    String desc = h.path("weatherDesc").path(0).path("value").asText("").toLowerCase();
                    double f = classify(desc);
                    if (f > best) {
                        best = f;
                        bestDesc = desc;
                    }
                }
                // 极端气温微调（高温/严寒同样推高即时配送需求）
                if (maxC >= 35) {
                    best *= 1.08;
                } else if (minC <= 0) {
                    best *= 1.06;
                }
                best = Math.max(0.85, Math.min(1.40, Math.round(best * 100.0) / 100.0));
                nf.put(date, best);
                nd.put(date, best != 1.0 ? labelOf(bestDesc) : "");
            }
            synchronized (lock) {
                factors.clear();
                factors.putAll(nf);
                descs.clear();
                descs.putAll(nd);
            }
            ok = true;
        } catch (Exception e) {
            // 网络/解析失败：降级为不可用，预测回落到仅节假日因子
            ok = false;
        }
    }

    /** 天气描述 → 需求乘性系数（启发式，暴雨/恶劣天气推高线上订单）。 */
    private static double classify(String desc) {
        if (desc.contains("thunder") || desc.contains("storm")) {
            return 1.30;
        }
        if (desc.contains("heavy rain") || desc.contains("torrential") || desc.contains("violent")) {
            return 1.25;
        }
        if (desc.contains("snow") || desc.contains("sleet") || desc.contains("blizzard")
                || desc.contains("ice pellets")) {
            return 1.20;
        }
        if (desc.contains("moderate rain") || desc.contains("moderate or heavy")) {
            return 1.15;
        }
        if (desc.contains("rain") || desc.contains("drizzle") || desc.contains("shower")) {
            return 1.08;
        }
        if (desc.contains("fog") || desc.contains("mist")) {
            return 1.05;
        }
        return 1.0;
    }

    /** 天气描述 → 中文标签（供前端备注展示）。 */
    private static String labelOf(String desc) {
        if (desc.contains("thunder") || desc.contains("storm")) {
            return "雷雨";
        }
        if (desc.contains("heavy rain") || desc.contains("torrential")) {
            return "大雨";
        }
        if (desc.contains("snow") || desc.contains("sleet") || desc.contains("blizzard")) {
            return "雪";
        }
        if (desc.contains("moderate rain")) {
            return "中雨";
        }
        if (desc.contains("rain") || desc.contains("drizzle") || desc.contains("shower")) {
            return "小雨";
        }
        if (desc.contains("fog") || desc.contains("mist")) {
            return "雾";
        }
        return "天气";
    }
}
