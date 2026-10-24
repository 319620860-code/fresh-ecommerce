package com.fresh.iot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fresh.entity.Order;
import com.fresh.entity.OrderItem;
import com.fresh.entity.Product;
import com.fresh.entity.TemperatureRecord;
import com.fresh.mapper.OrderItemMapper;
import com.fresh.mapper.OrderMapper;
import com.fresh.mapper.ProductMapper;
import com.fresh.mapper.TemperatureRecordMapper;
import com.fresh.service.impl.ColdChainServiceImpl;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * IoT MQTT 温度上报桥接（论文「不足与展望」4.3：IoT 全程温控的真实化演示）。
 *
 * <p>订阅公共 Broker（test.mosquitto.org，免注册）的 {@code fresh/iot/temperature/+} 主题，
 * 将 IoT 探针 / 模拟器上报的 JSON 温度（{@code {"productId":1,"temp":3.2,"zone":"COLD"}}，
 * 可选带 {@code orderNo}/{@code waybillNo} 绑定到具体订单/运单）
 * 写入 {@code temperature_record}（source=MQTT，超温标 WARN），与既有 IOT_MOCK 采样共用
 * 发货超温拦截与全程追溯链路。</p>
 *
 * <p>设计约束：</p>
 * <ul>
 *   <li>MQTT 客户端用自实现的 {@link MinimalMqttClient}（公网 Maven 镜像缺 Paho 制品）；</li>
 *   <li>连接失败/断线不阻塞应用启动，后台守护线程每 10 秒重建重连；</li>
 *   <li>Broker 不可用时整体降级关闭（{@code iot.mqtt.enabled=false}），其余功能不受影响；</li>
 *   <li>与 IOT_MOCK 定时采样互不排斥：两条数据源都进同一张表，追溯时按 source 区分。</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "iot.mqtt", name = "enabled", havingValue = "true")
public class IotMqttBridge {

    private static final Logger log = LoggerFactory.getLogger(IotMqttBridge.class);

    @Value("${iot.mqtt.host:test.mosquitto.org}")
    private String host;

    @Value("${iot.mqtt.port:1883}")
    private int port;

    @Value("${iot.mqtt.topic:fresh/iot/temperature/+}")
    private String topic;

    private final ProductMapper productMapper;
    private final TemperatureRecordMapper tempMapper;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile MinimalMqttClient client;

    @Autowired
    public IotMqttBridge(ProductMapper productMapper, TemperatureRecordMapper tempMapper,
                         OrderMapper orderMapper, OrderItemMapper orderItemMapper) {
        this.productMapper = productMapper;
        this.tempMapper = tempMapper;
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
    }

    @PostConstruct
    public void start() {
        connect();
        // 后台守护：连接未建立/已断开时每 10 秒重建重连（公共 Broker 偶发踢线属正常现象）
        Thread reconnector = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException e) {
                    return;
                }
                if (!isConnected()) {
                    connect();
                }
            }
        }, "iot-mqtt-reconnector");
        reconnector.setDaemon(true);
        reconnector.start();
    }

    private synchronized void connect() {
        try {
            MinimalMqttClient old = client;
            if (old != null) {
                old.close();
            }
            String clientId = "fresh-ecommerce-" + UUID.randomUUID().toString().substring(0, 8);
            MinimalMqttClient c = new MinimalMqttClient(host, port, clientId, topic, this::handleMessage);
            client = c;
            c.start();
            log.info("IoT MQTT 桥接启动：{}:{} topic={}（连通性由重连线程守护）", host, port, topic);
        } catch (Exception e) {
            log.warn("IoT MQTT 桥接启动失败（不影响主流程，稍后自动重连）：{}:{} err={}",
                    host, port, e.getMessage());
        }
    }

    /** 收到 Broker 推送：解析 JSON 温度 → 写库（超温标 WARN） */
    private void handleMessage(String topic, byte[] payload) {
        try {
            String text = new String(payload, StandardCharsets.UTF_8);
            JsonNode node = objectMapper.readTree(text);
            Long productId = node.hasNonNull("productId") ? node.get("productId").asLong() : null;
            double temp = node.hasNonNull("temp") ? node.get("temp").asDouble() : Double.NaN;
            if (productId == null || Double.isNaN(temp)) {
                return; // 非温度报文，忽略
            }
            // 安全加固 1：温度物理合理性校验。公共 Broker 任何人可发布，
            // 超出 [-60, 100]℃ 视为乱写/伪造，拒绝落库（防误拦截正常发货）。
            if (temp < -60 || temp > 100) {
                log.warn("IoT MQTT 拒绝越界温度上报：topic={} temp={}", topic, temp);
                return;
            }
            Product p = productMapper.selectById(productId);
            if (p == null) {
                return; // 非本系统商品，忽略
            }
            // 安全加固 2：payload 若带 merchantId，必须与商品归属一致，
            // 防止跨商家伪造温度（真实场景由网关设备证书保证，此处做最小校验）。
            if (node.hasNonNull("merchantId") && node.get("merchantId").canConvertToLong()) {
                long payloadMerchantId = node.get("merchantId").asLong();
                if (p.getMerchantId() == null || payloadMerchantId != p.getMerchantId()) {
                    log.warn("IoT MQTT 拒绝跨商家温度上报：productId={} payloadMerchantId={} actualMerchantId={}",
                            productId, payloadMerchantId, p.getMerchantId());
                    return;
                }
            }
            String zone = node.hasNonNull("zone") && !node.get("zone").asText().isBlank()
                    ? node.get("zone").asText().toUpperCase()
                    : ColdChainServiceImpl.resolveZone(p);
            double[] bounds = ColdChainServiceImpl.ZONE_BOUNDS.get(zone);
            boolean warn = bounds != null && (temp < bounds[0] || temp > bounds[1]);

            // 可选绑定：上报可带 orderNo / waybillNo，将本次温度归属到具体订单/运单。
            // 带单上报必须可解析且商品确实在该订单内，否则拒绝落库，避免伪造温度影响他人订单追溯。
            String orderNo = textField(node, "orderNo");
            String payloadWaybill = textField(node, "waybillNo");
            Long orderId = null;
            String waybillNo = null;
            if (orderNo != null || payloadWaybill != null) {
                Order order = orderNo != null
                        ? orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                                .eq(Order::getOrderNo, orderNo).last("limit 1"))
                        : orderMapper.selectOne(new LambdaQueryWrapper<Order>()
                                .eq(Order::getWaybillNo, payloadWaybill).last("limit 1"));
                if (order == null) {
                    log.warn("IoT MQTT 拒绝未知订单/运单的温度绑定：orderNo={} waybillNo={} productId={}",
                            orderNo, payloadWaybill, productId);
                    return;
                }
                if (order.getMerchantId() != null && !order.getMerchantId().equals(p.getMerchantId())) {
                    log.warn("IoT MQTT 拒绝跨商家订单温度绑定：orderNo={} productId={}", order.getOrderNo(), productId);
                    return;
                }
                Long bound = orderItemMapper.selectCount(new LambdaQueryWrapper<OrderItem>()
                        .eq(OrderItem::getOrderId, order.getId())
                        .eq(OrderItem::getProductId, productId));
                if (bound == null || bound == 0) {
                    log.warn("IoT MQTT 拒绝跨订单温度绑定：orderNo={} productId={}", order.getOrderNo(), productId);
                    return;
                }
                orderId = order.getId();
                waybillNo = payloadWaybill != null ? payloadWaybill
                        : (order.getWaybillNo() != null && !order.getWaybillNo().isBlank()
                            ? order.getWaybillNo() : "CC" + order.getOrderNo());
            }

            TemperatureRecord rec = new TemperatureRecord();
            rec.setProductId(productId);
            rec.setMerchantId(p.getMerchantId());
            rec.setOrderId(orderId);
            rec.setWaybillNo(waybillNo);
            rec.setZone(zone);
            rec.setTemp(BigDecimal.valueOf(Math.round(temp * 10.0) / 10.0));
            rec.setSource("MQTT");
            rec.setStatus(warn ? "WARN" : "OK");
            rec.setRecordedAt(LocalDateTime.now());
            tempMapper.insert(rec);
            if (warn) {
                log.warn("IoT MQTT 收到超温上报：productId={} zone={} temp={}（已记 WARN，发货将被拦截）",
                        productId, zone, rec.getTemp());
            }
        } catch (Exception e) {
            log.warn("IoT MQTT 消息处理失败：topic={} err={}", topic, e.getMessage());
        }
    }

    /** 连接状态（供运维/演示查询） */
    public boolean isConnected() {
        MinimalMqttClient c = client;
        return c != null && c.isAlive();
    }

    private static String textField(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            return null;
        }
        String value = node.get(field).asText();
        return value == null || value.isBlank() ? null : value.trim();
    }
}
