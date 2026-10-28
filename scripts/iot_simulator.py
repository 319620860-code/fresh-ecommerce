#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""冷链温度采样泵（论文 4.3 IoT 全程温控演示）。

数据流：
  本脚本 --HTTP--> POST /api/admin/cold-chain/sample --> 后端 ColdChainServiceImpl.mockSample()
                                                        --> temperature_record（source=IOT_MOCK）
                                                        --> 商家冷链页曲线 / 发货超温拦截

- 后端每 5 分钟自动采样一次（cold-chain.iot-interval-ms），本脚本用于演示时立刻补采样；
- 只依赖标准库，无需 MQTT Broker / paho-mqtt（MQTT 订阅入口默认关闭）；
- 同时给在途冷链订单按订单+运单补采样，演示「仓储 → 承运」全程温度链；
- Ctrl+C 退出。

用法：
  python scripts/iot_simulator.py                 # 每 15 秒触发一轮，Ctrl+C 退出
  python scripts/iot_simulator.py --once          # 只触发一轮
  python scripts/iot_simulator.py --interval 5    # 自定义间隔（秒）
  python scripts/iot_simulator.py --user admin --password 123456 --base http://localhost:8081
"""

import argparse
import json
import sys
import time
import urllib.error
import urllib.request

DEFAULT_BASE = "http://localhost:8081"


def api(base, method, path, body=None, token=None):
    req = urllib.request.Request(base + path, method=method)
    req.add_header("Content-Type", "application/json")
    if token:
        req.add_header("Authorization", "Bearer " + token)
    data = json.dumps(body).encode("utf-8") if body is not None else None
    try:
        with urllib.request.urlopen(req, data=data, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        try:
            return json.loads(e.read().decode("utf-8"))
        except Exception:
            return {"code": e.code, "message": str(e)}
    except urllib.error.URLError as e:
        print("无法连接后端 {}：{}（请先启动 Spring Boot）".format(base, e.reason))
        sys.exit(1)


def login(base, username, password):
    res = api(base, "POST", "/api/auth/login", {"username": username, "password": password})
    if res.get("code") != 200:
        print("登录失败：", res.get("message"))
        sys.exit(1)
    user = (res["data"].get("user") or {}).get("username")
    print("已登录平台管理员：", user)
    return res["data"].get("token")


def sample_once(base, token):
    res = api(base, "POST", "/api/admin/cold-chain/sample", token=token)
    if res.get("code") != 200:
        print("采样失败：", res.get("message"))
        return None
    return res.get("data")


def main():
    parser = argparse.ArgumentParser(description="冷链温度采样泵（演示用）")
    parser.add_argument("--base", default=DEFAULT_BASE, help="后端地址，默认 http://localhost:8081")
    parser.add_argument("--user", default="admin", help="平台管理员账号，默认 admin")
    parser.add_argument("--password", default="123456", help="密码，默认 123456")
    parser.add_argument("--interval", type=float, default=15.0, help="采样间隔秒数，默认 15")
    parser.add_argument("--once", action="store_true", help="只触发一轮后退出")
    args = parser.parse_args()

    base = args.base.rstrip("/")
    token = login(base, args.user, args.password)

    if args.once:
        written = sample_once(base, token)
        print("本轮写入采样 {} 条".format(written))
        return

    print("开始周期采样（每 {} 秒一轮，Ctrl+C 退出）".format(args.interval))
    total = 0
    try:
        while True:
            written = sample_once(base, token)
            if written is None:
                token = login(base, args.user, args.password)
            else:
                total += written
                print("[采样] 本轮写入 {} 条，累计 {} 条  {}".format(
                    written, total, time.strftime("%H:%M:%S")))
            time.sleep(args.interval)
    except KeyboardInterrupt:
        print("\n退出采样泵，累计写入 {} 条".format(total))


if __name__ == "__main__":
    main()
