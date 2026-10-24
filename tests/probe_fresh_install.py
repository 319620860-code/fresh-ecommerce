"""全新建库链路验证：模拟评委/新机器「只跑 SQL + 启动后端」的场景。

验证目标（都是本轮新增功能的依赖）：
  1. 新版 schema.sql 建出的库表数量 / 关键列齐全（含会员、优惠券、积分、行为、站内信）
  2. 后端首次启动时自动灌入的基础数据（商品/商家/活动）+ 新增的会员/券/积分/站内信种子
  3. 关键接口能正常返回：登录、会员信息、券包、领券中心、站内信未读数、推荐位

用法（需先把后端指向测试库并在 8099 端口启动）：
  BASE=http://localhost:8099 python tests/probe_fresh_install.py
"""
import json
import os
import urllib.request
import urllib.error

BASE = os.environ.get("BASE", "http://localhost:8099")
API = BASE + "/api"
TOKEN = {"v": None}


def call(method, path, body=None, auth=True):
    data = None
    headers = {"Content-Type": "application/json"}
    if body is not None:
        data = json.dumps(body, ensure_ascii=False).encode("utf-8")
    if auth and TOKEN["v"]:
        headers["Authorization"] = "Bearer " + TOKEN["v"]
    req = urllib.request.Request(API + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")


PASS, FAIL = [], []


def check(name, cond, detail=""):
    (PASS if cond else FAIL).append(name)
    print(("  PASS  " if cond else "  FAIL  ") + name + (("  -> " + str(detail)[:160]) if detail else ""))


def main():
    print("新库链路验证  BASE=%s" % BASE)

    print("\n[1] 登录与会员信息")
    status, resp = call("POST", "/auth/login", {"username": "user", "password": "123456"}, auth=False)
    ok = status == 200 and isinstance(resp, dict) and resp.get("data", {}).get("token")
    check("用户登录成功", ok, status)
    if not ok:
        return summary()
    TOKEN["v"] = resp["data"]["token"]

    status, resp = call("GET", "/member/info")
    data = resp.get("data") if isinstance(resp, dict) else None
    check("会员信息接口可用", status == 200 and isinstance(data, dict), status)
    if isinstance(data, dict):
        check("会员等级已初始化", data.get("levelName") or data.get("memberLevelName") or
              data.get("level") is not None, data)
        check("积分余额 > 0", (data.get("points") or 0) > 0, data.get("points"))

    print("\n[2] 优惠券（券包 / 领券中心）")
    status, resp = call("GET", "/coupons/my")
    data = resp.get("data") if isinstance(resp, dict) else None
    total = len(data) if isinstance(data, list) else -1
    check("券包接口可用", status == 200, status)
    check("券包已预置优惠券", total > 0, "count=%s" % total)

    status, resp = call("GET", "/coupons/claimable")
    data = resp.get("data") if isinstance(resp, dict) else None
    check("领券中心有可领券", status == 200 and isinstance(data, list) and len(data) > 0,
          "count=%s" % (len(data) if isinstance(data, list) else data))

    print("\n[3] 站内信 / 推荐位")
    status, resp = call("GET", "/notifications/unread-count")
    check("站内信未读数接口可用", status == 200, status)
    status, resp = call("GET", "/notifications")
    data = resp.get("data") if isinstance(resp, dict) else None
    check("站内信有数据", status == 200 and isinstance(data, (list, dict)) and data, status)

    status, resp = call("GET", "/products/recommend?limit=6")
    data = resp.get("data") if isinstance(resp, dict) else None
    check("推荐位接口可用", status == 200 and isinstance(data, list), status)
    check("推荐位有商品", isinstance(data, list) and len(data) > 0,
          "count=%s" % (len(data) if isinstance(data, list) else data))

    print("\n[4] 商品 / 活动基础数据")
    status, resp = call("GET", "/products?page=1&size=5")
    data = resp.get("data") if isinstance(resp, dict) else None
    records = (data or {}).get("records") if isinstance(data, dict) else None
    check("商品列表有数据", status == 200 and records, status)
    status, resp = call("GET", "/seckills")
    check("秒杀活动接口可用", status == 200, status)
    status, resp = call("GET", "/presales")
    check("预售活动接口可用", status == 200, status)

    summary()


def summary():
    print("\n结果: %d passed, %d failed" % (len(PASS), len(FAIL)))
    if FAIL:
        print("失败项: " + ", ".join(FAIL))
        raise SystemExit(1)


if __name__ == "__main__":
    main()
