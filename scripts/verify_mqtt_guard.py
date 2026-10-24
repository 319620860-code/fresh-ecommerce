#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""MQTT 桥接安全加固验证（一次性）：伪造 merchantId / 越界温度应被拒绝，合法消息应放行。"""
import time

import paho.mqtt.client as mqtt

client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION1, client_id="fresh-guard-verify")
client.connect("test.mosquitto.org", 1883, keepalive=60)
client.loop_start()
time.sleep(1)

cases = [
    ("伪造 merchantId（应拒绝）", '{"productId": 8, "merchantId": 99999, "temp": 3.0, "zone": "COLD"}'),
    ("越界温度 999℃（应拒绝）", '{"productId": 8, "temp": 999, "zone": "COLD"}'),
    ("合法带 merchantId（应放行）", '{"productId": 8, "merchantId": 1, "temp": 3.1, "zone": "COLD"}'),
]
for name, payload in cases:
    client.publish("fresh/iot/temperature/8", payload, qos=0)
    print("published:", name)
    time.sleep(2)

time.sleep(2)
client.loop_stop()
client.disconnect()
print("done")
