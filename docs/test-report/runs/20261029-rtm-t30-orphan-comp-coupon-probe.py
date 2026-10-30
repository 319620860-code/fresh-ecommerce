#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""T30 探针：SLA 硬超时「补偿券」在镜像上是无主引用（templateId=0），Java 上是有模板的真券。

背景（由 T28 差分定价矩阵复跑暴露）：
  · Java 种子模板 migration_p0p1_ops.sql 里有 `SLA_TIMEOUT_COMP`（履约超时补偿券，¥5 无门槛，
    per_limit 99，valid 30d，status=1），CouponServiceImpl#grantCompensation 按 templateCode 查真实
    模板 id，查不到就返回 -1（宁可不发，也不发无主券）。
  · 镜像 routes/admin.js `POST /api/admin/sla/scan` 直接 push 一条 `templateId: 0` 的 userCoupon，
    而镜像 data/seed.js 的 couponTemplates 只有 id 1~7，**根本没有 id=0**。
  · 于是镜像（=线上演示站）会出现：用户收到「已发放履约超时补偿券 ¥5」通知，券也进了"我的券"，
    但 lib/domain.js#userCouponVO 用 `find(...) || {}` 兜底 → name/threshold/amount 全空；
    availableCoupons 与 computePromotion 都 `if (!t) continue` → 这张券**永远用不掉**。

做法：镜像起一台 PERSIST=1 + 临时 STATE_FILE（绝不碰仓库里的 state.json），把种子里一单
      SHIPPED 订单的 expectedArrivalTime 改成 2 天前（模拟硬超时），跑 scan，再用受害用户
      （种子用户 user/123456）验证：通知有、券在列表里、试算不计、下单不扣。
      Java 侧用同一张补偿券（按模板名领取）跑同一笔试算，对照金额差。

判据：
  A 镜像 scan 产生的补偿券 templateId 是否在 couponTemplates 中存在（无主 → 缺陷）
  B 镜像「我的券」VO 是否缺 name/amount（空壳券）
  C 镜像试算/下单是否完全不认这张券（补偿承诺落空）
  D Java 同名补偿券试算是否减 ¥5（对照，证明口径分叉而不是"两边都不发"）
"""
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

JAVA = "http://localhost:8091"
MIRROR_DIR = "D:/biyesheji/fresh-ecommerce/web-preview"
PORT = 3186
NODE = "http://localhost:%d" % PORT
PWD = "Rtm30Test1"

FINDINGS = []


def log(s):
    print(s, flush=True)


def finding(sev, tag, title, evidence, impact, root, fix):
    FINDINGS.append((sev, tag, title))
    log("\n[%s|%s] %s\n  证据: %s\n  影响: %s\n  根因: %s\n  修复: %s"
        % (sev, tag, title, evidence, impact, root, fix))


class Api:
    def __init__(self, base):
        self.base = base
        self.token = None

    def call(self, method, path, body=None, params=None, token=None):
        url = self.base + path
        if params:
            url += "?" + "&".join("%s=%s" % (k, urllib.parse.quote(str(v))) for k, v in params.items())
        data = None if body is None else json.dumps(body).encode("utf-8")
        req = urllib.request.Request(url, data=data, method=method)
        req.add_header("Content-Type", "application/json")
        tok = self.token if token is None else token
        if tok:
            req.add_header("Authorization", "Bearer " + tok)
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                raw, http = r.read().decode("utf-8", "replace"), r.status
        except urllib.error.HTTPError as e:
            http, raw = e.code, e.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001
            return {"http": 0, "code": None, "msg": "TRANSPORT %s" % e, "data": None}
        try:
            j = json.loads(raw)
        except Exception:  # noqa: BLE001
            return {"http": http, "code": None, "msg": "NON-JSON", "data": None}
        return {"http": http, "code": j.get("code"), "msg": j.get("message"), "data": j.get("data")}

    def login(self, username, password):
        r = self.call("POST", "/api/auth/login", {"username": username, "password": password})
        self.token = (r["data"] or {}).get("token")
        return self.token


def node(script, env=None, marker=None):
    e = dict(os.environ)
    e.update(env or {})
    p = subprocess.run(["node", "-e", script], cwd=MIRROR_DIR, env=e,
                       capture_output=True, text=True, encoding="utf-8", errors="replace",
                       timeout=120)
    for line in (p.stdout or "").splitlines():
        if marker and line.startswith(marker):
            return line
    return None


def build_state(path):
    """用镜像自己的 store 生成一份临时状态，并把一单 SHIPPED 改成硬超时（不动仓库 state.json）。

    种子给 FDEMO0001SHIP 预置了 slaAlert，而 scan 遇"已有告警"即 continue，补偿券分支永远走不到
    → 连同该单历史告警一起删掉，才能复现首次判定硬超时的现场。
    """
    script = (
        "const db=require('./lib/store');const U=require('./lib/util');"
        "let hit=null;"
        "for(const o of db.state.orders.filter(x=>x.status==='SHIPPED')){"
        "o.expectedArrivalTime=U.fmt(Date.now()-2*86400000);o.freightAmount=6;"
        "db.state.slaAlerts=db.state.slaAlerts.filter(a=>a.orderNo!==o.orderNo);"
        "hit={orderNo:o.orderNo,userId:o.userId,alertsLeft:db.state.slaAlerts.length};break;}"
        "db.save();console.log('T30PATCH='+JSON.stringify(hit));"
    )
    line = node(script, {"PERSIST": "1", "STATE_FILE": path}, "T30PATCH=")
    if not line:
        raise RuntimeError("临时状态生成失败（镜像 store 未返回 T30PATCH 标记）")
    return json.loads(line.split("=", 1)[1])


def start_mirror(path):
    e = dict(os.environ)
    e.update({"PORT": str(PORT), "PERSIST": "1", "STATE_FILE": path})
    logf = open(os.path.join(tempfile.gettempdir(), "t30-mirror.log"), "w", encoding="utf-8")
    proc = subprocess.Popen(["node", "server.js"], cwd=MIRROR_DIR, env=e,
                            stdout=logf, stderr=subprocess.STDOUT)
    for _ in range(40):
        time.sleep(0.5)
        try:
            with urllib.request.urlopen(NODE + "/api/products?page=1&size=1", timeout=3) as f:
                if f.status == 200:
                    return proc
        except Exception:  # noqa: BLE001
            continue
    raise RuntimeError("镜像 :%d 启动超时" % PORT)


def java_comp_coupon_id(C):
    """Java 侧按名称领取「履约超时补偿券」，返回用户券 id。"""
    r = C.call("GET", "/api/coupons/claimable")
    cl = r["data"] or []
    cl = cl if isinstance(cl, list) else (cl.get("records") or [])
    tpl = next((t for t in cl if "补偿" in str(t.get("name") or "")), None)
    if not tpl:
        return None, None
    tid = tpl.get("templateId") or tpl.get("id")
    rr = C.call("POST", "/api/coupons/claim", {"templateId": tid})
    if rr["code"] != 200:
        return None, tpl.get("name")
    my = C.call("GET", "/api/coupons/my")
    lst = my["data"] or []
    lst = lst if isinstance(lst, list) else (lst.get("records") or [])
    hit = next((c for c in lst if c.get("templateId") == tid and c.get("status") == "UNUSED"), None)
    return (hit or {}).get("id"), tpl.get("name")


def main():
    log("\n================ T30 补偿券无主引用（镜像 vs Java） %s ================" % time.strftime("%F %T"))
    state_path = os.path.join(tempfile.gettempdir(), "t30-rtm-state.json")
    if os.path.exists(state_path):
        os.remove(state_path)

    patched = build_state(state_path)
    log("① 临时状态就绪（STATE_FILE=%s）：把 %s 改成硬超时，受害用户 id=%s"
        % (state_path, patched["orderNo"], patched["userId"]))

    st = json.load(open(state_path, encoding="utf-8"))
    victim = next((u for u in st["users"] if u["id"] == patched["userId"]), None)
    tpl_ids = [t["id"] for t in st["couponTemplates"]]
    log("   受害账号: %s ｜ 镜像券模板 id 池: %s（无 0）" % (victim["username"], tpl_ids))

    proc = start_mirror(state_path)
    try:
        N = Api(NODE)
        admin_token = N.login("admin", "123456")
        if not admin_token:
            raise RuntimeError("镜像 admin 登录失败")
        scan = N.call("POST", "/api/admin/sla/scan", {}, token=admin_token)
        log("② 镜像 SLA 扫描: code=%s 新增告警=%s" % (scan["code"], scan["data"]))

        N2 = Api(NODE)
        if not N2.login(victim["username"], "123456"):
            raise RuntimeError("镜像受害用户登录失败")
        my = N2.call("GET", "/api/coupons/my")
        lst = my["data"] or []
        lst = lst if isinstance(lst, list) else (lst.get("records") or [])
        sla = next((c for c in lst if str(c.get("couponCode") or "").startswith("SLA-")), None)
        if not sla:
            finding("P2", "T30-0", "镜像 SLA 扫描未产生补偿券（探针前置条件未满足，需复查）",
                    "scan=%s，我的券=%d 张，无 SLA- 前缀" % (scan["data"], len(lst)),
                    "本轮未判定", "-", "-")
            return 1

        orphan = sla.get("templateId") not in tpl_ids
        log("③ 补偿券本体: id=%s templateId=%s code=%s 在模板池中? %s"
            % (sla["id"], sla.get("templateId"), sla.get("couponCode"), "否（无主）" if orphan else "是"))
        log("   我的券 VO 原文: %s" % json.dumps(sla, ensure_ascii=False))
        if orphan:
            finding("P2", "T30-A",
                    "镜像发放的履约超时补偿券是无主引用：templateId 在 couponTemplates 中不存在",
                    "scan 后 userCoupon=%s（templateId=%s，code=%s），镜像模板 id 池=%s"
                    % (sla["id"], sla.get("templateId"), sla.get("couponCode"), tpl_ids),
                    "平台已对用户作出赔付承诺（见下一步通知），但券本体无法解析出任何模板字段；"
                    "商家/平台侧看不到券名，用户侧永远用不掉，承诺实质落空。",
                    "routes/admin.js:550 直接写 templateId: 0，而 data/seed.js 的 couponTemplates 只有 1~7；"
                    "Java 侧 CouponServiceImpl#grantCompensation 是按 templateCode=SLA_TIMEOUT_COMP 查真实模板，"
                    "查不到返回 -1 宁可不发。",
                    "镜像种子补 SLA_TIMEOUT_COMP 模板（¥5/无门槛/perLimit 99/valid 30d），"
                    "scan 按 templateCode 查 id 并按 Java 同格式生成 couponCode。")

        blanks = [k for k in ("name", "threshold", "amount") if sla.get(k) is None]
        log("④ 空壳字段: %s" % ("、".join(blanks) if blanks else "无"))
        if blanks:
            finding("P2", "T30-B",
                    "镜像「我的券」对无主模板渲染空壳：券名/门槛/面额全部缺失",
                    "VO 缺 %s（domain.js userCouponVO 用 find()||{} 吞掉引用失败）" % "、".join(blanks),
                    "用户界面出现一张没有名字、没有金额的券；前端按 amount 展示/排序时取到 undefined，"
                    "与 Java 侧显示「履约超时补偿券 满0减5」完全不同。",
                    "读时静默兜底空对象，掩盖了写侧的引用完整性问题（与 T27 死字段同族）。",
                    "种子补模板后引用即可解析；读侧保留兜底但不再掩盖。")

        calc0 = N2.call("POST", "/api/promotions/calculate",
                        {"lines": [{"productId": 1, "quantity": 1}], "usePoints": False})
        calc1 = N2.call("POST", "/api/promotions/calculate",
                        {"lines": [{"productId": 1, "quantity": 1}],
                         "couponIds": [sla["id"]], "usePoints": False})
        d0, d1 = (calc0["data"] or {}), (calc1["data"] or {})
        avail_ids = [c.get("id") for c in (d0.get("availableCoupons") or [])]
        log("⑤ 镜像试算: 不选券 couponDiscount=%s payable=%s ｜ 选补偿券 couponDiscount=%s payable=%s"
            % (d0.get("couponDiscount"), d0.get("payable"), d1.get("couponDiscount"), d1.get("payable")))
        log("   availableCoupons 是否含补偿券: %s" % ("含" if sla["id"] in avail_ids else "不含"))
        if (d1.get("couponDiscount") or 0) == (d0.get("couponDiscount") or 0):
            finding("P2", "T30-C",
                    "镜像补偿券在试算/下单链路上完全无效（承诺 ¥5 实际抵扣 0）",
                    "选券前后 couponDiscount 均为 %s、payable %s→%s；availableCoupons 过滤掉该券"
                    % (d0.get("couponDiscount"), d0.get("payable"), d1.get("payable")),
                    "通知写着「已发放 ¥5 无门槛补偿券」，用户下单时抵扣为 0——线上演示若恰好跑到硬超时场景，"
                    "现场点券会出现『券在列表里但选不中/不生效』。",
                    "computePromotion 与 availableCoupons 都以 `模板能解析` 为前置（if(!t) continue），"
                    "无主券被静默丢弃而不是报错。",
                    "补模板后自动恢复；同时镜像 scan 与 Java 同口径生成 couponCode，避免幂等键分叉。")

        # 下单链路复核：带上补偿券下单，看实付是否包含 ¥5 抵扣
        N2.call("POST", "/api/addresses", {"receiver": "T30", "phone": "13910030003",
                                          "province": "四川省", "city": "成都市", "district": "武侯区",
                                          "detail": "科华北路 66 号", "inColdZone": 1, "isDefault": 1})
        ad = N2.call("GET", "/api/addresses", params={"page": 1, "size": 50})
        dd = ad["data"] or {}
        addrs = dd.get("records") if isinstance(dd, dict) else dd
        addrs = [a for a in (addrs or []) if "成都" in str(a.get("city") or "")]
        if addrs:
            oc = N2.call("POST", "/api/orders", {"productId": 1, "quantity": 1,
                                                 "addressId": addrs[0]["id"],
                                                 "couponId": sla["id"]})
            od = oc["data"] or {}
            log("⑥ 镜像带补偿券下单: code=%s total=%s couponDiscount=%s pay=%s"
                % (oc["code"], od.get("totalAmount"), od.get("couponDiscount"), od.get("payAmount")))
            if oc["code"] == 200 and (od.get("couponDiscount") or 0) == 0:
                log("   → 下单同样不抵扣（与试算一致，补偿实质失效）")
            if oc["code"] == 200 and od.get("orderNo"):
                N2.call("POST", "/api/orders/%s/cancel" % od["orderNo"], {"reason": "T30 探针清理"})

        notif = N2.call("GET", "/api/notifications", params={"page": 1, "size": 20})
        nd = notif["data"] or {}
        nl = nd.get("records") if isinstance(nd, dict) else nd
        hit = [x for x in (nl or []) if "补偿券" in str(x.get("title") or "")]
        log("⑦ 受害用户是否收到补偿承诺通知: %s" % ("是 → " + hit[0]["title"] if hit else "否"))

        # Java 对照
        J = Api(JAVA)
        juser = "rtm30_jv_probe"
        J.call("POST", "/api/auth/register", {"username": juser, "password": PWD,
                                             "nickname": "T30对照", "phone": "13910030004"})
        J.login(juser, PWD)
        jcid, jname = java_comp_coupon_id(J)
        if jcid:
            jc0 = J.call("POST", "/api/promotions/calculate",
                         {"lines": [{"productId": 1, "quantity": 1}], "usePoints": False})
            jc1 = J.call("POST", "/api/promotions/calculate",
                         {"lines": [{"productId": 1, "quantity": 1}], "couponIds": [jcid], "usePoints": False})
            jd0, jd1 = (jc0["data"] or {}), (jc1["data"] or {})
            j_delta = (jd1.get("couponDiscount") or 0) - (jd0.get("couponDiscount") or 0)
            n_delta = (d1.get("couponDiscount") or 0) - (d0.get("couponDiscount") or 0)
            log("⑧ Java 对照: 模板「%s」领取后券 id=%s，试算 couponDiscount %s → %s，payable %s → %s"
                % (jname, jcid, jd0.get("couponDiscount"), jd1.get("couponDiscount"),
                   jd0.get("payable"), jd1.get("payable")))
            log("   抵扣增量对照: Java +%.2f ｜ 镜像 +%.2f" % (j_delta, n_delta))
            if j_delta != n_delta:
                finding("P2", "T30-D",
                        "两侧补偿券抵扣口径分叉：Java 同名券减 ¥%s，镜像同名券减 ¥%s"
                        % (j_delta, n_delta),
                        "Java 选券 couponDiscount %s→%s（payable %s→%s）；镜像选券 %s→%s（payable %s→%s）"
                        % (jd0.get("couponDiscount"), jd1.get("couponDiscount"), jd0.get("payable"),
                           jd1.get("payable"), d0.get("couponDiscount"), d1.get("couponDiscount"),
                           d0.get("payable"), d1.get("payable")),
                        "同一份 SLA 赔付承诺，后端真值兑现、线上演示站不兑现（或反之）；"
                        "演示时按 Java 讲的规则在镜像上不可复现。",
                        "Java 补偿券靠 migration 幂等种子（SLA_TIMEOUT_COMP）落地，镜像种子从未同步该模板；"
                        "发布链漏同步 data/seed.js 的同族问题（见 2026-10-28 记录）。",
                        "镜像 seed.js 增加与 Java 字段同口径的 SLA_TIMEOUT_COMP 模板行，"
                        "store.js 启动时按 templateCode 行级补种（老落盘状态也自愈）。")
            else:
                log("   → 两侧同额抵扣 ✅（口径已对齐）")
        else:
            log("⑧ Java 对照: 未能领取补偿券模板（模板缺失或已达限领），跳过")

        # 通知本体取证
        return 0
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=10)
        except Exception:  # noqa: BLE001
            proc.kill()
        if os.path.exists(state_path):
            os.remove(state_path)
        log("\n（临时实例 :%d 已停止，临时 STATE_FILE 已删除；仓库 state.json 未参与）" % PORT)


if __name__ == "__main__":
    import urllib.parse  # noqa: F401  (Api.call 内引用)
    sys.exit(main())
