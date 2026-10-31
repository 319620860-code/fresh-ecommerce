package com.fresh.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 高德 Web 服务（REST）封装：地理编码 + 驾车路径规划。
 *
 * <p>Key 只从环境变量读取（AMAP_WEB_KEY），绝不下发前端；未配置或调用失败一律返回 null，
 * 由调用方回退到本地的直线距离/估算 ETA，保证地图与下单主链路不被第三方可用性绑架。</p>
 */
@Service
public class AmapWebService {

    private static final Logger log = LoggerFactory.getLogger(AmapWebService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_GEO_CACHE = 1000;
    private static final int MAX_ROUTE_CACHE = 500;
    private static final int MAX_POLYLINE_POINTS = 800;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();
    private final Map<String, CacheEntry<GeoPoint>> geoCache = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<RouteResult>> routeCache = new ConcurrentHashMap<>();

    @Value("${amap.web.key:}")
    private String key;
    @Value("${amap.web.geocode-url:https://restapi.amap.com/v3/geocode/geo}")
    private String geocodeUrl;
    @Value("${amap.web.route-url:https://restapi.amap.com/v5/direction/driving}")
    private String routeUrl;
    @Value("${amap.web.timeout-ms:4500}")
    private long timeoutMs;

    public boolean enabled() {
        return StringUtils.hasText(key);
    }

    public GeoPoint geocode(String address) {
        if (!enabled() || !StringUtils.hasText(address)) {
            return null;
        }
        String norm = address.trim().replaceAll("\\s+", "");
        GeoPoint cached = readCache(geoCache, norm);
        if (cached != null) {
            return cached;
        }
        try {
            String url = geocodeUrl + "?key=" + enc(key) + "&address=" + enc(norm);
            JsonNode root = getJson(url);
            JsonNode first = root.path("geocodes").path(0);
            String location = first.path("location").asText("");
            String[] ll = location.split(",");
            // v3 正把省/市/区放在 geocode 顶层；兼容 regeo 的 addressComponent 包装
            JsonNode comp = first.has("addressComponent") ? first.path("addressComponent") : first;
            String province = textOf(comp.path("province"));
            String city = textOf(comp.path("city"));
            String district = textOf(comp.path("district"));
            String formatted = first.path("formatted_address").asText(norm);
            if (ll.length != 2) {
                return cacheRegion(norm, new GeoPoint(null, null, formatted, province, city, district));
            }
            // 省/市/区县级只能给出行政区中心点，配送定位误差过大：坐标视为不可信，
            // 但结构化区县仍然有效，要留给调用方做地址校准
            String level = first.path("level").asText("");
            if (level.isEmpty() || "国家".equals(level) || "省".equals(level)
                    || "市".equals(level) || "区县".equals(level)
                    || "开发区".equals(level) || "未知".equals(level)) {
                return cacheRegion(norm, new GeoPoint(null, null, formatted, province, city, district));
            }
            GeoPoint point = new GeoPoint(
                    Double.parseDouble(ll[0]), Double.parseDouble(ll[1]),
                    formatted, province, city, district);
            writeCache(geoCache, norm, point, MAX_GEO_CACHE, Duration.ofHours(24).toMillis());
            return point;
        } catch (Exception e) {
            log.warn("高德地理编码失败: {}", e.getMessage());
            return null;
        }
    }

    private GeoPoint cacheRegion(String norm, GeoPoint point) {
        writeCache(geoCache, norm, point, MAX_GEO_CACHE, Duration.ofHours(24).toMillis());
        return point;
    }

    private static String textOf(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        String v = (node.isArray() ? node.path(0).asText("") : node.asText("")).trim();
        return v.isEmpty() ? null : v;
    }

    public RouteResult driving(double fromLng, double fromLat, double toLng, double toLat) {
        if (!enabled()) {
            return null;
        }
        String cacheKey = String.format("%.5f,%.5f->%.5f,%.5f", fromLng, fromLat, toLng, toLat);
        RouteResult cached = readCache(routeCache, cacheKey);
        if (cached != null) {
            return cached;
        }
        try {
            String url = routeUrl + "?key=" + enc(key)
                    + "&origin=" + fromLng + "," + fromLat
                    + "&destination=" + toLng + "," + toLat
                    + "&show_fields=cost,polyline";
            JsonNode root = getJson(url);
            JsonNode path = root.path("route").path("paths").path(0);
            double distance = path.path("distance").asDouble(0);
            int durationSec = path.path("cost").path("duration").asInt(0);
            if (distance <= 0 || durationSec <= 0) {
                return null;
            }
            List<double[]> polyline = new ArrayList<>();
            for (JsonNode step : path.path("steps")) {
                appendPolyline(polyline, step.path("polyline").asText(""));
            }
            if (polyline.size() > MAX_POLYLINE_POINTS) {
                List<double[]> sampled = new ArrayList<>(MAX_POLYLINE_POINTS);
                int step = (int) Math.ceil(polyline.size() / (double) MAX_POLYLINE_POINTS);
                for (int i = 0; i < polyline.size(); i += step) {
                    sampled.add(polyline.get(i));
                }
                sampled.add(polyline.get(polyline.size() - 1));
                polyline = sampled;
            }
            RouteResult result = new RouteResult(
                    Math.round(distance / 10.0) / 100.0,
                    (int) Math.ceil(durationSec / 60.0),
                    polyline);
            writeCache(routeCache, cacheKey, result, MAX_ROUTE_CACHE, Duration.ofMinutes(5).toMillis());
            return result;
        } catch (Exception e) {
            log.warn("高德路径规划失败: {}", e.getMessage());
            return null;
        }
    }

    private JsonNode getJson(String url) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("HTTP " + resp.statusCode());
        }
        JsonNode root = MAPPER.readTree(resp.body());
        if (!"1".equals(root.path("status").asText())) {
            throw new IllegalStateException("infocode=" + root.path("infocode").asText()
                    + ", info=" + root.path("info").asText());
        }
        return root;
    }

    private static void appendPolyline(List<double[]> target, String raw) {
        if (!StringUtils.hasText(raw)) {
            return;
        }
        for (String seg : raw.split(";")) {
            String[] ll = seg.split(",");
            if (ll.length != 2) {
                continue;
            }
            try {
                double lng = Double.parseDouble(ll[0]);
                double lat = Double.parseDouble(ll[1]);
                if (target.isEmpty()) {
                    target.add(new double[]{lng, lat});
                } else {
                    double[] last = target.get(target.size() - 1);
                    if (last[0] != lng || last[1] != lat) {
                        target.add(new double[]{lng, lat});
                    }
                }
            } catch (NumberFormatException ignored) {
                // 单点脏数据跳过，不影响整条路线
            }
        }
    }

    private static String enc(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }

    private static <T> T readCache(Map<String, CacheEntry<T>> cache, String key) {
        CacheEntry<T> entry = cache.get(key);
        if (entry == null) {
            return null;
        }
        if (entry.expireAt < System.currentTimeMillis()) {
            cache.remove(key);
            return null;
        }
        return entry.value;
    }

    private static <T> void writeCache(Map<String, CacheEntry<T>> cache, String key, T value,
                                       int maxSize, long ttlMs) {
        if (cache.size() >= maxSize) {
            cache.clear();
        }
        cache.put(key, new CacheEntry<>(value, System.currentTimeMillis() + ttlMs));
    }

    /**
     * 地理编码结果。坐标可能为空（区县级等粗粒度结果只给行政区中心点，不可用于配送定位），
     * 但结构化的省/市/区仍然有效，可用于把手填的「武侯」校准成权威的「武侯区」。
     */
    /**
     * 沿路径按比例取点：ratio∈[0,1]，相邻点用等距圆柱近似算距离（同城几公里内误差可忽略）。
     * 返回 [longitude, latitude]，路径为空时返回 null。
     */
    public static double[] interpolate(List<double[]> polyline, double ratio) {
        if (polyline == null || polyline.isEmpty()) {
            return null;
        }
        double t = Math.max(0, Math.min(1, ratio));
        if (polyline.size() == 1 || t == 0) {
            return polyline.get(0);
        }
        if (t >= 1) {
            return polyline.get(polyline.size() - 1);
        }
        double[] dists = new double[polyline.size() - 1];
        double total = 0;
        for (int i = 1; i < polyline.size(); i++) {
            double[] a = polyline.get(i - 1);
            double[] b = polyline.get(i);
            double mid = Math.toRadians((a[1] + b[1]) / 2);
            double dx = (b[0] - a[0]) * Math.cos(mid) * 111.32;
            double dy = (b[1] - a[1]) * 110.57;
            dists[i - 1] = Math.sqrt(dx * dx + dy * dy);
            total += dists[i - 1];
        }
        if (total <= 0) {
            return polyline.get(0);
        }
        double target = total * t;
        for (int i = 0; i < dists.length; i++) {
            if (target > dists[i]) {
                target -= dists[i];
                continue;
            }
            double k = dists[i] == 0 ? 0 : target / dists[i];
            double[] a = polyline.get(i);
            double[] b = polyline.get(i + 1);
            return new double[]{a[0] + (b[0] - a[0]) * k, a[1] + (b[1] - a[1]) * k};
        }
        return polyline.get(polyline.size() - 1);
    }

    public record GeoPoint(Double longitude, Double latitude, String formattedAddress,
                           String province, String city, String district) {
        public boolean hasCoordinate() {
            return longitude != null && latitude != null;
        }
    }

    public record RouteResult(double distanceKm, int durationMinutes, List<double[]> polyline) {
    }

    private record CacheEntry<T>(T value, long expireAt) {
    }
}
