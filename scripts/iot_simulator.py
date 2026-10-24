#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""冷链 IoT 温度探针模拟器（论文 4.3 IoT 全程温控演示）。

数据流：
  本脚本 --publish(MQTT)--> test.mosquitto.org:1883 --> 后端 IotMqttBridge 订阅落库
                                                  \-> 前端冷链监控页（WSS:8081）实时渲染

- 商品清单经后端 API 获取（登录 shop 账号），无需直连数据库；
- 温度绕温区中心随机游走；5% 概率触发「冷机故障」（超温数周期后恢复），
  用于演示实时告警 + 发货超温拦截；
- Ctrl+C 退出。

依赖：paho-mqtt（pip install paho-mqtt）
"""

import json
import random
import sys
import time
import urllib.error
import urllib.request

import paho.mqtt.client as mqtt

BASE_URL = "http://localhost:8081/api"
BROKER_HOST = "test.mosquitto.org"
BROKER_PORT = 1883
TOPIC_TEMPLATE = "fresh/iot/temperature/{}"
INTERVAL_SECONDS = 3
FAULT_PROBABILITY = 0.05
FAULT_TICKS = 8

# 与后端 ColdChainServiceImpl 保持一致
ZONE_BOUNDS = {
    "COLD": (0.0, 4.0),
    "FROZEN": (-22.0, -15.0),
    "NORMAL": (0.0, 25.0),
    "AMBIENT": (0.0, 30.0),
}
ZONE_CENTER = {"COLD": 2.0, "FROZEN": -18.0, "NORMAL": 18.0, "AMBIENT": 22.0}


def api(method, path, body=None, token=None):
    """极简 HTTP 调用（stdlib only）"""
    req = urllib.request.Request(BASE_URL + path, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    data = json.dumps(body).encode("utf-8") if body is not None else None
    try:
        with urllib.request.urlopen(req, data=data, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        # 业务错误走 HTTP 200 + body.code；HTTP 错误时尝试解析 body
        try:
            return json.loads(e.read().decode("utf-8"))
        except Exception:
            return {"code": e.code, "message": str(e)}


def login(username="shop", password="123456"):
    res = api("POST", "/auth/login", {"username": username, "password": password})
    if res.get("code") != 200:
        print("登录失败：", res.get("message"))
        sys.exit(1)
    token = res["data"].get("token")
    print("已登录商家账号：", res["data"].get("username"))
    return token


def fetch_cold_products(token):
    res = api("GET", "/merchant/products?size=100", token=token)
    if res.get("code") != 200:
        print("获取商品失败：", res.get("message"))
        sys.exit(1)
    records = res["data"].get("records") or []
    return [p for p in records if p.get("coldChainRequired") == 1]


def zone_of(p):
    if p.get("tempZone"):
        return str(p["tempZone"]).upper()
    if p.get("freshnessLevel") == "FROZEN":
        return "FROZEN"
    if p.get("freshnessLevel") == "COLD":
        return "COLD"
    return "NORMAL"


def main():
    token = login()
    products = fetch_cold_products(token)
    if not products:
        print("当前商家无冷链商品，请先在「商品管理」标记「必须冷链」。")
        sys.exit(0)

    zones = {p["id"]: zone_of(p) for p in products}
    temps = {p["id"]: ZONE_CENTER[zones[p["id"]]] for p in products}
    faults = {}  # productId -> 剩余故障周期

    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION1, client_id="fresh-iot-sim-" + str(random.randint(1000, 9999)))
    client.connect(BROKER_HOST, BROKER_PORT, keepalive=60)
    client.loop_start()
    print("已连接公共 Broker {}:{}，开始模拟 {} 个冷链探针上报（Ctrl+C 退出）".format(
        BROKER_HOST, BROKER_PORT, len(products)))

    try:
        while True:
            for p in products:
                pid = p["id"]
                zone = zones[pid]
                lo, hi = ZONE_BOUNDS[zone]
                if faults.get(pid, 0) == 0 and random.random() < FAULT_PROBABILITY:
                    faults[pid] = FAULT_TICKS
                    print("[故障注入] 「{}」冷机故障，温度即将超限".format(p["name"]))
                if faults.get(pid, 0) > 0:
                    t = hi + random.uniform(3, 6)
                    faults[pid] -= 1
                else:
                    t = temps[pid] + random.uniform(-0.6, 0.6)
                    t = max(lo + 0.5, min(hi - 0.5, t))
                temps[pid] = t
                payload = json.dumps(
                    {"productId": pid, "merchantId": p.get("merchantId"), "temp": round(t, 1), "zone": zone},
                    ensure_ascii=False,
                )
                client.publish(TOPIC_TEMPLATE.format(pid), payload, qos=0)
                flag = " <== 超温!" if t < lo or t > hi else ""
                print("[上报] {:<12} {} {:>6.1f}℃{}".format(p["name"], zone, t, flag))
            time.sleep(INTERVAL_SECONDS)
    except KeyboardInterrupt:
        print("\n退出模拟器")
    finally:
        client.loop_stop()
        client.disconnect()


if __name__ == "__main__":
    main()
