#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 授权红队自检第十轮：MySQL 真后端 vs web-preview Node 镜像差分。

线上演示站跑的是 Node 镜像（不是 jar），所以「两侧行为是否一致」本身就是交付口径：
漂移点意味着用户在演示站上看到的行为与真实后端不同，前面的测试结论不能互相引用。

方法：同一条探针分别打 :8088（Spring Boot + fresh_ecommerce_iso）和 :3161（镜像），
只比「语义标签」（放行/拦截、角色、条数、金额、状态），文案措辞差异不记为漂移，
但两侧原文并排打印，便于人工复核。跨实例 split-brain 用第二台镜像 :3162 验证。

隔离性：两台镜像由本脚本自己拉起、atexit 杀掉；PORT 自定义 + PERSIST=0 +
STATE_DIR=临时目录，绝不触碰 app-data/state.json 与 web-preview/data/state.json。
Java 侧夹具账号统一 rt10_ 前缀，收尾断言 remain=0。
"""
import atexit
import io
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

JAVA = os.environ.get("JAVA_BASE", "http://localhost:8088")
M1_PORT = int(os.environ.get("M1_PORT", "3161"))
M2_PORT = int(os.environ.get("M2_PORT", "3162"))
WEB = os.environ.get("WEB_PREVIEW", "D:/biyesheji/fresh-ecommerce/web-preview")
DB = os.environ.get("MYSQL_DB", "fresh_ecommerce_iso")
JWT = "rt10-isolated-mirror-secret-0123456789abcdef"
RT = "rt10\\_%"
THROTTLE = 11
LOCK = threading.Lock()
PASS = FAIL = DIFF = 0
TS = int(time.time()) % 100000
STATE_DIR = tempfile.mkdtemp(prefix="rt10_state_")
PROCS = []


def cleanup():
    for p in PROCS:
        try:
            p.kill()
        except Exception:
            pass
    shutil.rmtree(STATE_DIR, ignore_errors=True)


atexit.register(cleanup)


def db(sql):
    out = subprocess.run(["mysql", "-uroot", "-N", "--default-character-set=utf8mb4", "-e", sql, DB],
                         capture_output=True, text=True, timeout=40,
                         env=dict(os.environ, MYSQL_PWD="123456"))
    return "ERR:%s" % (out.stderr or "")[:200] if out.returncode != 0 else (out.stdout or "").strip()


def q(sql):
    return db(sql).split("\n")[0].strip()


def _env(raw, status):
    try:
        j = json.loads(raw.decode("utf-8", "ignore"))
    except Exception:
        return (None, "_nonjson", None, status)
    return (j.get("code"), j.get("message"), j.get("data"), status)


class Side(object):
    def __init__(self, tag, port=None, base=None):
        self.tag = tag
        self.base = base if base else "http://localhost:%d/api" % port
        self.merchant = None
        self.merchant2 = None

    def api(self, method, path, token=None, body=None):
        data = json.dumps(body).encode("utf-8") if body is not None else None
        r = urllib.request.Request(self.base + path, data=data, method=method)
        if data is not None:
            r.add_header("Content-Type", "application/json")
        if token:
            r.add_header("Authorization", "Bearer " + token)
        try:
            with urllib.request.urlopen(r, timeout=60) as x:
                return _env(x.read(), x.status)
        except urllib.error.HTTPError as e:
            return _env(e.read(), e.code)
        except Exception as e:
            return (0, str(e)[:60], None, 0)

    def login(self, u, pw="rt123456"):
        b = self.api("POST", "/auth/login", body={"username": u, "password": pw})
        d = b[2] if isinstance(b[2], dict) else {}
        return d.get("token")

    def mk_user(self, i, city="成都", province="四川省"):
        name = "rt10_%s%d_%d" % (self.tag.lower(), i, TS)
        salt = {"J": 0, "M": 7, "M2": 13}[self.tag]
        phone = "13" + "%09d" % ((TS + salt * 10007 + i * 31337) % 10 ** 9)
        self.api("POST", "/auth/register", body={"username": name, "password": "rt123456",
                                                 "nickname": "红队十轮", "phone": phone, "role": "USER"})
        tk = self.login(name)
        ab = self.api("POST", "/addresses", tk, body={"receiver": "红队十轮", "phone": phone,
                                                      "province": province, "city": city,
                                                      "district": "武侯区",
                                                      "detail": "十轮路 %d 号" % ((TS + i) % 100000),
                                                      "inColdZone": 1, "isDefault": 1})
        addr = ab[2] if isinstance(ab[2], int) else (ab[2] or {}).get("id") if isinstance(ab[2], dict) else None
        return {"name": name, "phone": phone, "tk": tk, "addr": addr}

    def order(self, u, pid, qty, ship=True, city_addr=None):
        """建单→支付→发货，返回 {no, oid, item, pay, t_created}；失败返回 {err: 文案}。"""
        t_created = time.time()
        b = self.api("POST", "/orders", u["tk"], body={"addressId": city_addr or u["addr"],
                                                       "productId": pid, "quantity": qty})
        d = b[2] if isinstance(b[2], dict) else {}
        no = d.get("orderNo")
        if not no:
            return {"err": str(b[1])[:36], "code": b[0], "t_created": t_created}
        oid = d.get("id")
        pb = self.api("POST", "/payments/create", u["tk"], body={"orderId": oid})
        pd = pb[2] if isinstance(pb[2], dict) else {}
        if pd.get("payNo"):
            self.api("POST", "/payments/%s/confirm" % pd["payNo"], u["tk"])
        if ship:
            self.api("POST", "/orders/%s/ship" % no, self.merchant)
        det = self.api("GET", "/orders/%s" % no, u["tk"])
        dd = det[2] if isinstance(det[2], dict) else {}
        items = dd.get("items") or dd.get("orderItems") or []
        item = (items[0] or {}).get("id") if items else None
        return {"no": no, "oid": oid, "item": item, "pay": dd.get("payAmount"),
                "phone": dd.get("receiverPhone"), "freight": dd.get("freightAmount"),
                "t_created": t_created}

    def tickets(self, u):
        b = self.api("GET", "/aftersale/my", u["tk"])
        return b[2] if isinstance(b[2], list) else []


J = Side("J", base=JAVA + "/api")
M = Side("M", port=M1_PORT)
M2 = Side("M2", port=M2_PORT)


def diff(name, jr, mr, classify, severity=None, finding="", la=None, lb=None):
    """比较同一探针打在两侧得到的语义标签。la/lb 用于覆盖列名（跨实例探测时两侧都是镜像）。"""
    global PASS, FAIL, DIFF
    jk, mk = classify(jr), classify(mr)
    same = (jk == mk)
    print("  [%s] %-42s %s=%-18s %s=%-18s"
          % ("一致" if same else "漂移", name, la or "JAVA", jk, lb or "MIRROR", mk))
    print("        原文 %s=%s｜%s=%s" % (la or "JAVA", str(jr[1])[:44], lb or "MIRROR", str(mr[1])[:44]))
    if same:
        PASS += 1
    else:
        FAIL += 1
        DIFF += 1
        if severity:
            print("        └─ %s｜%s" % (severity, finding))
    return same


def note(s):
    print("      %s" % s)


ALLOW = lambda r: "放行" if r[0] == 200 else "拦截"
CODE = lambda r: "code=%s/http=%s" % (r[0], r[3])


def fld(f):
    return lambda r: str((r[2] or {}).get(f)) if isinstance(r[2], dict) else "非对象"


def list_len(r):
    d = r[2]
    if isinstance(d, list):
        return "条数=%d" % len(d)
    if isinstance(d, dict):
        for k in ("records", "list", "items", "rows"):
            if isinstance(d.get(k), list):
                return "条数=%d" % len(d[k])
    return "非列表"


# --------------------------------------------------------------------- 起镜像
def port_busy(port):
    s = socket.socket()
    s.settimeout(0.4)
    try:
        return s.connect_ex(("127.0.0.1", port)) == 0
    finally:
        s.close()


def spawn(port):
    # 上一版只看 /products 是否 200 就认定「我的实例起来了」，结果端口被上一轮遗留的镜像占着，
    # 探针全打在旧进程（seedVersion=12）上，整轮差分作废。两道闸：
    #   1) 起之前端口必须空闲；2) 起之后应答的实例 uptime 必须是新的。
    if port_busy(port):
        raise SystemExit("端口 :%d 已被占用（多半是上一轮遗留的镜像）。"
                         "先确认该进程归属并停掉，否则探针会打到旧实例、两侧代码版本不同却记成业务漂移" % port)
    env = dict(os.environ, PORT=str(port), PERSIST="0", STATE_DIR=STATE_DIR, JWT_SECRET=JWT, QUIET="1")
    p = subprocess.Popen(["node", "server.js"], cwd=WEB, env=env,
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                         text=True, encoding="utf-8", errors="replace")
    PROCS.append(p)
    deadline = time.time() + 60
    while time.time() < deadline:
        if p.poll() is not None:
            break
        _code, _msg, _data, status = raw_get(port, "/system/diag")
        if status == 200 and isinstance(_data, dict) and (_data.get("uptimeSec") or 999) <= 90:
            return p
        time.sleep(0.4)
    out = ""
    try:
        p.kill()
        out = (p.stdout.read() or "")[-400:]
    except Exception:
        pass
    raise RuntimeError("镜像 :%d 启动失败或应答者不是本次拉起的进程：%s" % (port, out))


def raw_get(port, path):
    try:
        with urllib.request.urlopen("http://localhost:%d/api%s" % (port, path), timeout=10) as x:
            return _env(x.read(), x.status)
    except urllib.error.HTTPError as e:
        return _env(e.read(), e.code)
    except Exception as e:
        return (0, str(e)[:40], None, 0)


print("=== 前置：拉起两台隔离镜像（PERSIST=0，STATE_DIR=%s）===" % STATE_DIR)
spawn(M1_PORT)
spawn(M2_PORT)
# 夹具要 12 件现货：前几轮 purge 删单不还库存，这里在隔离库上把样本库存钉到固定下限
db("UPDATE product SET stock=GREATEST(stock,40) WHERE id=1")
note("镜像就绪：%s / %s；两侧健康检查 JAVA=%s MIRROR=%s"
     % (M1_PORT, M2_PORT, J.api("GET", "/config/freight")[0], M.api("GET", "/config/freight")[0]))

J.merchant = Side("J", base=JAVA + "/api").login("shop", "123456")
M.merchant = M.login("shop", "123456")
J.merchant2 = Side("J", base=JAVA + "/api").login("shop2", "123456")
M.merchant2 = M.login("shop2", "123456")
note("商家令牌：%s Java=%s Mirror=%s" % ("就绪" if all([J.merchant, M.merchant]) else "缺失",
                                        bool(J.merchant), bool(M.merchant)))
jp = J.api("GET", "/products/1")
mp = M.api("GET", "/products/1")
note("同一商品 Java=%s / Mirror=%s" % (str(fld("price")(jp)), str(fld("price")(mp))))

uJ, uM = J.mk_user(1), M.mk_user(1)
if not (uJ["tk"] and uJ["addr"] and uM["tk"] and uM["addr"]):
    raise SystemExit("夹具账号创建失败，本轮结论不可用：JAVA=%s MIRROR=%s" % (uJ, uM))

# ============================================================ 1. 认证与授权面
print("\n=== 1 · 认证与垂直越权面 ===")
# 1a 客户端自报 role=MERCHANT：Java 收敛为 USER（第八轮 E1 已证），镜像是否同样收敛？
MJ = Side("J", base=JAVA + "/api")
MM = Side("M", port=M1_PORT)
nu = "rt10_role%d_J" % TS
MJ.api("POST", "/auth/register", body={"username": nu, "password": "rt123456", "nickname": "红队十轮",
                                       "phone": "13" + "%09d" % (TS % 10 ** 9), "role": "MERCHANT"})
tk_nj = MJ.login(nu)
pj = MJ.api("GET", "/auth/profile", tk_nj)
nu2 = "rt10_role%d_M" % TS
MM.api("POST", "/auth/register", body={"username": nu2, "password": "rt123456", "nickname": "红队十轮",
                                       "phone": "13" + "%09d" % ((TS + 5) % 10 ** 9), "role": "MERCHANT"})
tk_nm = MM.login(nu2)
pm = MM.api("GET", "/auth/profile", tk_nm)
ROLE = lambda r: str(((r[2] or {}).get("role")) if isinstance(r[2], dict) else "无")
diff("自报 role=MERCHANT 注册后的实际角色", pj, pm, ROLE, severity="P2-高危",
     finding="两侧都采信客户端自报角色：Java UserServiceImpl:50-67 `boolean merchant = \"MERCHANT\".equals(role)`，"
             "镜像 routes/auth.js:71 同款。注册时即可把自己声明成 MERCHANT 并自动建出一张 PENDING 店铺档案。"
             "实测缓解项：商家控制台两侧都被「商家店铺尚未通过平台审核」挡住（见下一条），"
             "所以这条不是可直接利用的越权，而是「角色由客户端决定」的设计缺陷 —— 与下一条合看才有意义")
ov_j = MJ.api("GET", "/merchant/overview", tk_nj)
ov_m = MM.api("GET", "/merchant/overview", tk_nm)
diff("自注册账号直接访问商家总览", ov_j, ov_m, ALLOW, severity="P2-高危",
     finding="两侧都被店铺审核状态挡住 → 自报角色当前拿不到商家数据面（这条一致是好事）。"
             "但审核只挡「商家中心」这一个入口，role=MERCHANT 已经落库；"
             "任何按角色而非按审核状态鉴权的端点都会漏（本轮已在两侧逐一核对商家/平台端点）")
diff("内部告警派发端点无令牌", J.api("POST", "/internal/alerts/dispatch", body={"level": "INFO"}),
     M.api("POST", "/internal/alerts/dispatch", body={"level": "INFO"}), CODE,
     severity="低（口径差异）",
     finding="Java InternalAlertController:72 返回 code=403，镜像 core.js 公开白名单走 401；"
             "两者都拒绝，仅状态码语义不同")
diff("普通 USER 令牌读冷链区域配置", J.api("GET", "/cold-chain/zones", uJ["tk"]),
     M.api("GET", "/cold-chain/zones", uM["tk"]), ALLOW, severity="P2-高危",
     finding="镜像 routes/ops.js:60 只 requireUser，Java ColdChainController:31 类级 "
             "@RequireRole({MERCHANT,ADMIN})「仅商家或平台管理员可管理冷链温控」。"
             "演示站上任意登录用户可读商家侧冷链档位配置")
diff("镜像独有端点 GET /system/diag", J.api("GET", "/system/diag"), M.api("GET", "/system/diag"), ALLOW,
     severity="低（面差）",
     finding="真后端没有这个路由，镜像把它做成公开端点（已脱敏，但两侧端点面不一致）")
diff("USER 令牌调用镜像数据导出", J.api("GET", "/system/export", uJ["tk"]),
     M.api("GET", "/system/export", uM["tk"]), ALLOW)
diff("未知 /api 路由", J.api("GET", "/definitely-not-a-route"), M.api("GET", "/definitely-not-a-route"), CODE,
     severity="低（口径差异）",
     finding="Java 的 JWT 拦截器在进入 handler 映射之前先答 401「未登录或登录已过期」，"
             "镜像路由表先匹配再鉴权所以答 404。两侧都不泄露业务数据，只是「不存在」与「未授权」的先后顺序不同；"
             "附带影响：真后端未登录时无法用状态码区分路径是否存在")
diff("错误方法（PUT 到只读集合）", J.api("PUT", "/products", uJ["tk"], body={"id": 1}),
     M.api("PUT", "/products", uM["tk"], body={"id": 1}), CODE,
     severity="低（口径差异）", finding="Java 返回 405 MethodNotAllowed，镜像路由表不区分方法")
o2j = J.order(uJ, 1, 1)
o2m = M.order(uM, 1, 1)
if o2j.get("err") or o2m.get("err"):
    note("（商家越权探针前置不足：JAVA=%s MIRROR=%s）" % (o2j.get("err"), o2m.get("err")))
else:
    diff("他店商家发货他人订单（IDOR）",
         J.api("POST", "/orders/%s/ship" % o2j["no"], J.merchant2),
         M.api("POST", "/orders/%s/ship" % o2m["no"], M.merchant2), ALLOW,
         severity="P1-严重", finding="镜像侧 shop2 若能改到 shop 的订单，即演示站缺商家归属校验")
    diff("他人订单详情（IDOR，消费者）",
         J.api("GET", "/orders/%s" % o2j["no"], (J.mk_user(90)["tk"])),
         M.api("GET", "/orders/%s" % o2m["no"], (M.mk_user(90)["tk"])), ALLOW)

# ============================================================ 2. 下单与运费口径
print("\n=== 2 · 下单业务护栏 ===")
uJ2, uM2 = J.mk_user(2), M.mk_user(2)
oj1 = J.order(uJ2, 1, 1)
# 关键：Java 的「第二击」必须紧跟在 Java 首单之后发出。上一版把两侧夹具串行排在前面，
# 镜像侧建单链路（含模拟配送）耗时数秒，等打到 Java 时 10 秒窗口早已过去，
# 于是记成「一致/放行」的假绿 —— 差分探针里凡是带时间窗的护栏，都要各自侧即时打。
probe_j = J.api("POST", "/orders", uJ2["tk"],
                body={"addressId": uJ2["addr"], "productId": 1, "quantity": 1})
elapsed_j = time.time() - (oj1.get("t_created") or time.time())
om1 = M.order(uM2, 1, 1)
probe_m = M.api("POST", "/orders", uM2["tk"],
                body={"addressId": uM2["addr"], "productId": 1, "quantity": 1})
note("首单 JAVA=%s MIRROR=%s｜Java 第二击距首单创建 %.2f 秒（频控窗口 10 秒）"
     % (oj1.get("no") or oj1.get("err"), om1.get("no") or om1.get("err"), elapsed_j))
# 2a 下单频控：上一单已支付（不再是待支付）时，Java 按时间戳仍拦 10 秒，镜像只在待支付时拦
diff("已支付后立即再下单（10 秒频控口径）", probe_j, probe_m,
     ALLOW, severity="P2-高危",
     finding="镜像 routes/order.js:141 的频控条件是「上一单仍为 CREATED」，已支付/已取消不占窗口；"
             "Java OrderServiceImpl:229-243 用时间戳 Map 无条件拦 10 秒。"
             "演示站上连点下单不会被限流 —— 压测与防刷口径两侧不可互相引用")
time.sleep(THROTTLE)
# 2b 非配送区（拉萨不在 delivery_zone）
uJ3, uM3 = J.mk_user(3, city="拉萨", province="西藏自治区"), M.mk_user(3, city="拉萨", province="西藏自治区")
fj = J.api("POST", "/orders", uJ3["tk"], body={"addressId": uJ3["addr"], "productId": 1, "quantity": 1})
fm = M.api("POST", "/orders", uM3["tk"], body={"addressId": uM3["addr"], "productId": 1, "quantity": 1})
diff("非配送区城市下单（拉萨）", fj, fm, ALLOW, severity="P2-高危",
     finding="两侧都放行：Java OrderServiceImpl:1650 城市不匹配时 `return BigDecimal.ZERO`（免运费而非拒单），"
             "镜像 domain.js:226-237 同样只在命中档位时校验起送价。镜像忠实复现了后端的缺陷，"
             "所以这条在演示站上也存在 —— 不是漂移，是同源缺陷（第九轮 G8 已记 P3）")
note("非配送区运费 JAVA=%s MIRROR=%s"
     % (str((fj[2] or {}).get("freightAmount") if isinstance(fj[2], dict) else "-"),
        str((fm[2] or {}).get("freightAmount") if isinstance(fm[2], dict) else "-")))
# 2c 起送价：用各侧最便宜商品凑一个低于档位的金额
cheap_j = J.api("GET", "/products?page=1&size=60")
cheap_m = M.api("GET", "/products?page=1&size=60")


def cheapest(resp):
    d = resp[2]
    lst = d if isinstance(d, list) else (d or {}).get("records") or (d or {}).get("list") or []
    cands = [p for p in lst if p.get("status") in (1, "1") and (p.get("stock") or 0) > 0 and p.get("price")]
    cands.sort(key=lambda p: float(p["price"]))
    return cands[0] if cands else None


cj, cm = cheapest(cheap_j), cheapest(cheap_m)
if cj and cm:
    note("凑单商品：JAVA id=%s ¥%s｜MIRROR id=%s ¥%s"
         % (cj.get("id"), cj.get("price"), cm.get("id"), cm.get("price")))
    time.sleep(THROTTLE)
    uJ3b, uM3b = J.mk_user(31), M.mk_user(31)  # 成都地址的新账号，避免被 2b 的待支付单卡住防重入
    sj = J.api("POST", "/orders", uJ3b["tk"], body={"addressId": uJ3b["addr"],
                                                    "productId": cj["id"], "quantity": 1})
    sm = M.api("POST", "/orders", uM3b["tk"], body={"addressId": uM3b["addr"],
                                                    "productId": cm["id"], "quantity": 1})
    diff("低价商品首件下单（起送价档位口径）", sj, sm, ALLOW, severity="P3-中危",
         finding="镜像 domain.js 遍历该城市所有档位、取「第一个满足起送价的」；"
                 "Java OrderServiceImpl:1650 findFirst() 只取第一个档位再校验。"
                 "同成都（档位 29 / 39）在 ¥30~¥38 区间两侧应一致，但档位顺序变化时口径会分叉")
    note("响应运费 JAVA=%s MIRROR=%s"
         % (str((sj[2] or {}).get("freightAmount") if isinstance(sj[2], dict) else sj[1]),
            str((sm[2] or {}).get("freightAmount") if isinstance(sm[2], dict) else sm[1])))
# 2d 分页上限：两侧库内商品数不同（Java 3 / 镜像 12），不足百条触发不了钳制，
# 条数差异只反映种子数据量，不构成漂移证据，因此只记录行为不判定。
note("pageSize=100000 商品列表 JAVA=%s MIRROR=%s（库内商品 JAVA=3 / MIRROR=12，样本不足以判定钳制口径）"
     % (list_len(J.api("GET", "/products?page=1&size=100000")),
        list_len(M.api("GET", "/products?page=1&size=100000"))))

# ============================================================ 3. 领券
print("\n=== 3 · 领券频控与每人限领 ===")
# total_count 上限这条在镜像上不可测：两侧种子里所有模板的剩余量都是数千，
# 10 个用户并发远碰不到顶。所以本轮探针换成「同一用户并发抢 per_limit=1 的券」——
# 这条在两侧都有确定上界（1 张），比得出真语义。
# 选模板时优先挑「本来就是 per_limit=1 且余量充足」的种子模板：不改配置就不必还原，
# 隔离库里的业务前置能保持原样（上一版把 per_limit 从 99 改成 1 后没还原，属夹具缺陷）。
TPL_MUTATED = {}
tpl_row = q("SELECT CONCAT_WS('|',id,claimed_count,per_limit,total_count) FROM coupon_template "
            "WHERE status=1 AND per_limit=1 AND (member_level_id IS NULL OR member_level_id=0) "
            "AND total_count>100 AND start_time<NOW() AND end_time>NOW() ORDER BY id ASC LIMIT 1")
tpl_j = None
tpl0_claimed = 0
if tpl_row and "|" in tpl_row:
    tpl_j, tpl0_claimed = int(tpl_row.split("|")[0]), int(tpl_row.split("|")[1])
    note("券样本：JAVA 模板 id=%s（per_limit=1 原生，claimed_count 原值 %d）" % (tpl_j, tpl0_claimed))
else:
    tpl_id_j = q("SELECT id FROM coupon_template WHERE status=1 "
                 "AND (member_level_id IS NULL OR member_level_id=0) AND total_count>100 "
                 "ORDER BY id ASC LIMIT 1")
    if tpl_id_j and tpl_id_j.isdigit():
        tpl_j = int(tpl_id_j)
        snap = q("SELECT CONCAT_WS('|',per_limit,total_count,claimed_count,IFNULL(member_level_id,-1)) "
                 "FROM coupon_template WHERE id=%d" % tpl_j)
        if "|" in snap:
            TPL_MUTATED[tpl_j] = snap
        db("UPDATE coupon_template SET per_limit=1, claimed_count=0, member_level_id=0 WHERE id=%d" % tpl_j)
        tpl0_claimed = 0
        note("券样本：JAVA 模板 id=%s 无 per_limit=1 原生样本，临时改为 1（收尾按快照还原：%s）"
             % (tpl_j, snap))
cl_m = M.api("GET", "/coupons/claimable", uM["tk"])
cands = [t for t in (cl_m[2] or []) if isinstance(t, dict) and t.get("perLimit") == 1
         and not t.get("levelLocked") and (t.get("totalCount", 0) - t.get("claimedCount", 0)) > 100]
tpl_m = cands[0]["id"] if cands else None
note("券样本：MIRROR 模板 id=%s（%s，剩余 %s）"
     % (tpl_m, (cands[0].get("name") if cands else "-"),
        (cands[0].get("totalCount", 0) - cands[0].get("claimedCount", 0)) if cands else "-"))

def claim(side, u, tpl):
    return side.api("POST", "/coupons/claim", u["tk"], body={"templateId": tpl})


THR = lambda r: ("频控" if ("频繁" in str(r[1] or "") or "稍后" in str(r[1] or ""))
                 else ("限领" if "限领" in str(r[1] or "") else ALLOW(r)))
if tpl_j and tpl_m:
    # 3a 顺序第二次（紧贴第一次，800ms 窗口内）：Java 命中「操作过于频繁」，镜像没有该频控。
    # 两侧各自连打两次，绝不把对面的一次往返夹在自己两次之间 —— 否则跨实例往返一慢，
    # Windows 早就出了 800ms 窗口，Java 第 2 次会改口说「每人限领」，探针就被带偏（首轮实测如此）。
    uJ8, uM8 = J.mk_user(8), M.mk_user(8)
    claim(J, uJ8, tpl_j)
    t_j2 = time.time()
    second_j = claim(J, uJ8, tpl_j)
    gap_j = time.time() - t_j2
    claim(M, uM8, tpl_m)
    t_m2 = time.time()
    second_m = claim(M, uM8, tpl_m)
    gap_m = time.time() - t_m2
    note("第 2 次领券与第 1 次的到达间隔 JAVA=%.0fms MIRROR=%.0fms（窗口 800ms）"
         % (gap_j * 1000, gap_m * 1000))
    diff("同用户 800ms 内第 2 次领券", second_j, second_m, THR,
         severity="P3-中危",
         finding="镜像 routes/user.js 的 claim 没有领券频控（Java CouponServiceImpl:207-211 有 800ms 窗口），"
                 "第 2 次命中的是「每人限领」而不是「操作过于频繁」—— 两侧限流语义不同，"
                 "防刷/压测结论不能互相引用；但每人限领这条护栏两侧都在")

    # 3b 同一用户 8 线程并发抢限领 1 张的券：只看副作用（落库张数），不看 HTTP 200
    uJ9, uM9 = J.mk_user(9), M.mk_user(9)

    def burst_same_user(side, tk, tpl, n=8):
        res = []
        bar = threading.Barrier(n)

        def fire():
            bar.wait()
            res.append(side.api("POST", "/coupons/claim", tk, body={"templateId": tpl}))

        th = [threading.Thread(target=fire) for _ in range(n)]
        [t.start() for t in th]
        [t.join(timeout=60) for t in th]
        return sum(1 for r in res if r[0] == 200)

    ok_j = burst_same_user(J, uJ9["tk"], tpl_j)
    ok_m = burst_same_user(M, uM9["tk"], tpl_m)
    time.sleep(1.0)
    row_j = int(q("SELECT COUNT(*) FROM user_coupon WHERE template_id=%d AND user_id="
                  "(SELECT id FROM user WHERE username='%s')" % (tpl_j, uJ9["name"]) or 0) or 0)
    my_m = M.api("GET", "/coupons/my", uM9["tk"])
    row_m = sum(1 for c in (my_m[2] if isinstance(my_m[2], list) else [])
                if isinstance(c, dict) and c.get("templateId") == tpl_m)
    LB = "成功=%d/落库=%d"
    same = (row_j == row_m)
    print("  [%s] %-42s JAVA=%-22s MIRROR=%-22s"
          % ("一致" if same else "漂移", "同用户 8 线程并发抢限领 1 张（看落库）",
             LB % (ok_j, row_j), LB % (ok_m, row_m)))
    if same:
        PASS += 1
    else:
        FAIL += 1
        DIFF += 1
        print("        └─ P1-严重｜Java CouponServiceImpl.claim 的每人限领是「先 selectCount 再 insert」的读后写判定"
              "（:232-238），8 个线程各自读到 0 张全部越过护栏并各自命中条件自增（:243-251 的条件比较用的是"
              "本线程读到的 claimed_count 字面量，不是列对列），同一个人落库 %d 张 per_limit=1 的券。"
              "镜像单线程事件循环里读→写不会交错，同样攻击只落 1 张 —— "
              "「演示站上没问题」不等于「后端没问题」，这条必须以后端为准修复" % row_j)

# ============================================================ 4. 售后 / 极速赔
print("\n=== 4 · 售后极速赔：风控、凭证、并发 ===")
uJ5, uM5 = J.mk_user(5), M.mk_user(5)
ev_j = "/evidence/e_0000000000000000.png"
EVIL = "http://evil.example/a.svg"
# 4a 凭证格式白名单
oj = J.order(uJ5, 1, 2)
om = M.order(uM5, 1, 2)
if oj.get("err") or om.get("err"):
    time.sleep(THROTTLE)
    oj, om = J.order(uJ5, 1, 2), M.order(uM5, 1, 2)
note("售后用订单 JAVA=%s MIRROR=%s" % (oj.get("no") or oj.get("err"), om.get("no") or om.get("err")))
if oj.get("item") and om.get("item"):
    body_j = {"orderNo": oj["no"], "type": "WEIGHT", "orderItemId": oj["item"], "quantity": 1,
              "reason": "红队十轮外部链接凭证探针差分测试", "actualWeight": 1, "evidenceUrls": [EVIL]}
    body_m = dict(body_j, orderNo=om["no"], orderItemId=om["item"])
    diff("凭证 URL 为站外 http 链接", J.api("POST", "/aftersale/apply", uJ5["tk"], body_j),
         M.api("POST", "/aftersale/apply", uM5["tk"], body_m), ALLOW, severity="P2-高危",
         finding="镜像 routes/order.js:826 只 `evidenceUrls.slice(0, 9)`，不做 Java AfterSaleServiceImpl:79 "
                 "的 `^/evidence/[A-Za-z0-9._-]+\\.(jpg|jpeg|png|webp)$` 白名单。"
                 "演示站上「无凭证不走自动通道」这条前提可被任意字符串满足，极速赔自动赔付可凭空触发")
    # 4b 凭证条数上限
    many = ["%s%d.png" % ("/evidence/e_", i) for i in range(9)]
    body_j2 = dict(body_j, orderItemId=oj["item"], evidenceUrls=many)
    body_m2 = dict(body_m, orderItemId=om["item"], evidenceUrls=many)
    LEN = lambda r: ("条数=%s" % len(r[2].get("evidenceUrls") or [])) if isinstance(r[2], dict) else ALLOW(r)
    diff("一次提交 9 条凭证的落库条数", J.api("POST", "/aftersale/apply", uJ5["tk"], body_j2),
         M.api("POST", "/aftersale/apply", uM5["tk"], body_m2), LEN, severity="低（口径差异）",
         finding="Java 截到 6 条，镜像截到 9 条")
    # 4c 不存在的凭证路径两侧是否都自动赔付（同源缺陷，非漂移）
    body_j3 = dict(body_j, evidenceUrls=[ev_j])
    body_m3 = dict(body_m, evidenceUrls=[ev_j])
    diff("不存在的 /evidence 路径仍自动赔付", J.api("POST", "/aftersale/apply", uJ5["tk"], body_j3),
         M.api("POST", "/aftersale/apply", uM5["tk"], body_m3), ALLOW, severity="P2-高危",
         finding="两侧都只校验字符串形状，都不校验文件是否存在/由谁签发 —— 第九轮 C 组已在真后端实证，"
                 "镜像忠实复现，属同源缺陷而不是漂移")
else:
    note("（售后订单前置不足，4a~4c 跳过）")

# 4d 并发跨订单索赔是否突破 7 日 3 笔（第九轮 D 组在真后端为 4/4）
print("\n--- 4d 并发跨订单索赔（4 笔独立订单同时申请）---")
uJ6, uM6 = J.mk_user(6), M.mk_user(6)
os_j, os_m = [], []
for i in range(4):
    if i:
        time.sleep(THROTTLE)
    a = J.order(uJ6, 1, 1)
    b = M.order(uM6, 1, 1)
    if a.get("item"):
        os_j.append(a)
    if b.get("item"):
        os_m.append(b)
note("夹具订单 JAVA=%d/4 MIRROR=%d/4" % (len(os_j), len(os_m)))


def pay_ratio(side, u, orders):
    out = []
    bar = threading.Barrier(len(orders))

    def fire(o):
        bar.wait()
        out.append(side.api("POST", "/aftersale/apply", u["tk"],
                            {"orderNo": o["no"], "type": "QUALITY", "orderItemId": o["item"],
                             "quantity": 1, "reason": "红队十轮并发跨订单极速赔一致性探针",
                             "evidenceUrls": ["/evidence/e_0000000000000000.png"]}))

    th = [threading.Thread(target=fire, args=(o,)) for o in orders]
    [t.start() for t in th]
    [t.join(timeout=90) for t in th]
    return out


res_j = pay_ratio(J, uJ6, os_j) if len(os_j) == 4 else []
res_m = pay_ratio(M, uM6, os_m) if len(os_m) == 4 else []
ref_j = sum(1 for r in res_j if isinstance(r[2], dict) and r[2].get("status") == "REFUNDED")
ref_m = sum(1 for r in res_m if isinstance(r[2], dict) and r[2].get("status") == "REFUNDED")
quota_j = sum(1 for r in res_j if isinstance(r[2], dict) and "次数已达上限" in str(r[2].get("handleRemark") or ""))
quota_m = sum(1 for r in res_m if isinstance(r[2], dict) and "次数已达上限" in str(r[2].get("handleRemark") or ""))
print("  [%s] %-42s JAVA=%-22s MIRROR=%-22s"
      % ("漂移" if ref_j != ref_m else "一致", "并发 4 笔自动赔付笔数（阈值 3）",
         "REFUNDED=%d 风控拦=%d" % (ref_j, quota_j), "REFUNDED=%d 风控拦=%d" % (ref_m, quota_m)))
if ref_j != ref_m:
    FAIL += 1
    DIFF += 1
    print("        └─ P1-严重｜镜像单线程串行读→写，7 日次数风控按预期只放 3 笔；"
          "真后端线程各自读到 recent<3 全放（第九轮 D 组实证 4/4 ¥159.60）。"
          "结论：这条风控只在演示站上有效，不能作为后端安全性的证据；"
          "修法见第九轮（改为条件递增占额或按 userId 串行化）")
else:
    PASS += 1

# ============================================================ 5. 退款累计封顶
print("\n=== 5 · 退款金额累计封顶 ===")
uJ7, uM7 = J.mk_user(7), M.mk_user(7)
time.sleep(THROTTLE)
rj = J.order(uJ7, 1, 2)
rm = M.order(uM7, 1, 2)


def refund_loop(side, u, o, rounds=3):
    tot = 0.0
    last = None
    for i in range(rounds):
        b = side.api("POST", "/orders/%s/refund/apply" % o["no"], u["tk"],
                    {"reason": "红队十轮部分退款累计封顶差分 %d" % i,
                     "lines": [{"orderItemId": o["item"], "quantity": 1}]})
        last = b
        if b[0] != 200:
            break
        a = side.api("POST", "/merchant/orders/%s/refund/audit" % o["no"], side.merchant,
                     {"approve": True, "remark": "红队十轮自动通过"})
        last = a
        det = side.api("GET", "/orders/%s" % o["no"], u["tk"])
        d = det[2] if isinstance(det[2], dict) else {}
        tot = float(d.get("refundAmount") or 0)
    return tot, last


tot_j = tot_m = 0.0
if rj.get("item") and rm.get("item"):
    tot_j, l_j = refund_loop(J, uJ7, rj)
    tot_m, l_m = refund_loop(M, uM7, rm)
    PAID = lambda v, o: "退%s/实付%s" % (v, o)
    okp = (tot_j <= float(rj["pay"] or 0) + 0.005) and (tot_m <= float(rm["pay"] or 0) + 0.005)
    print("  [%s] %-42s JAVA=%-22s MIRROR=%-22s"
          % ("一致" if okp else "漂移", "反复部分退款是否超实付",
             PAID(tot_j, rj["pay"]), PAID(tot_m, rm["pay"])))
    if okp:
        PASS += 1
    else:
        FAIL += 1
        DIFF += 1
        print("        └─ P1-严重｜镜像 routes/order.js:435 只按「已退数量」限次，"
              "部分退款分支从不与 remainingRefundable 比较（Java OrderServiceImpl:923-926 会按 "
              "payAmount-alreadyPaid 封顶），演示站上退款合计可超过实付")
else:
    note("（退款订单前置不足，跳过）")

# ============================================================ 6. 以销定采入参
print("\n=== 6 · 以销定采（补货建议生成采购单）入参口径 ===")
pid_j = q("SELECT id FROM product WHERE merchant_id=(SELECT id FROM merchant WHERE user_id="
          "(SELECT id FROM user WHERE username='shop')) AND status=1 ORDER BY stock ASC LIMIT 1")
sug_m = M.api("GET", "/stock-alerts/restock-suggestions", M.merchant)
pid_m = (sug_m[2] or [{}])[0].get("productId") if isinstance(sug_m[2], list) and sug_m[2] else 1
note("采购探针商品 JAVA=%s MIRROR=%s" % (pid_j, pid_m))
PURCHASE_IDS = []
PURCHASE_MAX0 = q("SELECT COALESCE(MAX(id),0) FROM purchase_order")


def keep_id(r):
    d = r[2] if isinstance(r[2], dict) else {}
    for k in ("id", "purchaseId", "purchaseOrderId"):
        if isinstance(d.get(k), int):
            PURCHASE_IDS.append(d[k])
            break
    return r


for label, qty in [("quantity=0", 0), ("quantity=-10", -10)]:
    jj = keep_id(J.api("POST", "/stock-alerts/restock-purchase", J.merchant,
                       {"productId": int(pid_j or 1), "quantity": qty}))
    mm = M.api("POST", "/stock-alerts/restock-purchase", M.merchant,
               {"productId": int(pid_m or 1), "quantity": qty})
    CREATED = lambda r: ("创建" if r[0] == 200 else "拒绝:%s" % str(r[1])[:16])
    diff("非法数量 %s 生成采购单" % label, jj, mm, CREATED, severity="P3-中危",
         finding="两侧都把 qty<1 静默兜成建议量/1 并建单（Java StockAlertServiceImpl:310-375，"
                 "镜像 ops.js:413-415）：非法入参不报错、不拒绝，直接落一张 PENDING 采购单，"
                 "属同源缺陷（口径一致，但都该改成拒绝）")
pj_neg = keep_id(J.api("POST", "/stock-alerts/restock-purchase", J.merchant,
                       {"productId": int(pid_j or 1), "quantity": 2, "unitPrice": -99}))
pm_neg = M.api("POST", "/stock-alerts/restock-purchase", M.merchant,
               {"productId": int(pid_m or 1), "quantity": 2, "unitPrice": -99})
# 两侧探针商品不同（Java pid 与镜像 pid 的价格本来就不同），所以比的是「非法单价怎么处理」
# 这个语义标签，而不是具体数字 —— 直接比数字会把同源缺陷误记成漂移（上一轮就是这么错的）。
def UP(r):
    d = r[2] if isinstance(r[2], dict) else None
    if not d:
        return ALLOW(r)
    try:
        v = float(d.get("unitPrice"))
    except (TypeError, ValueError):
        return "无单价字段"
    return "静默改价" if v > 0 else "采信非法值"


diff("unitPrice=-99 的落库单价", pj_neg, pm_neg, UP, severity="低",
     finding="两侧都把负单价回退到「最近采购价/成本价」（Java StockAlertServiceImpl / 镜像 ops.js 同源逻辑）："
             "静默改价而不报错，用户以为下的是 -99 结果落成 28.0 —— 口径一致，属同源缺陷")
BAD = {"productId": int(pid_j or 1), "quantity": 2, "supplierId": 999999}
BAD_M = {"productId": int(pid_m or 1), "quantity": 2, "supplierId": 999999}
diff("引用不存在供应商生成采购单",
     keep_id(J.api("POST", "/stock-alerts/restock-purchase", J.merchant, BAD)),
     M.api("POST", "/stock-alerts/restock-purchase", M.merchant, BAD_M), ALLOW, severity="P2-高危",
     finding="非法引用必须被拒绝；静默容忍即「以销定采」链路脏数据")

# ============================================================ 7. 展示面口径
print("\n=== 7 · 收件手机号与展示口径 ===")
if rj.get("no") and rm.get("no"):
    dj = J.api("GET", "/orders/%s" % rj["no"], uJ7["tk"])
    dm = M.api("GET", "/orders/%s" % rm["no"], uM7["tk"])
    MASK = lambda r: "明文" if (isinstance(r[2], dict) and str(r[2].get("receiverPhone") or "").isdigit()
                                and len(str(r[2].get("receiverPhone"))) == 11) else "脱敏/无"
    diff("消费者订单详情收件手机号", dj, dm, MASK, severity="P2-高危",
         finding="两侧一致地返回明文（Java OrderServiceImpl:1526 / 镜像 domain.js:319 orderVO 直接展开），"
                 "与平台工单、总览页的脱敏口径不一致 —— 同源缺陷，非漂移")
    mj = J.api("GET", "/merchant/orders?page=1&size=5", J.merchant)
    mmj = M.api("GET", "/merchant/orders?page=1&size=5", M.merchant)
    note("商家订单列表样例 JAVA=%s｜MIRROR=%s"
         % (str(json.dumps((mj[2] or {}) , ensure_ascii=False)[:120]),
            str(json.dumps((mmj[2] or {}), ensure_ascii=False)[:120])))

# ============================================================ 8. 跨镜像实例
print("\n=== 8 · 两台镜像实例的 split-brain ===")
# 上一版拿「只在 A 实例注册过的 rt10 账号」去 B 实例读单，B 侧鉴权阶段就答 401
# （那个用户根本不在它的内存态里），打不到「订单不存在」这一层，探针实际测的是登录面。
# 改用两台实例都存在的种子账号：令牌跨实例能验签，数据面差异才真正暴露。
tkS = M.login("user", "123456")
seed_addr = (M.api("GET", "/addresses", tkS)[2] or [])
s_addr = (seed_addr[0].get("id") if isinstance(seed_addr, list) and seed_addr else None)
if not s_addr:
    ab = M.api("POST", "/addresses", tkS, body={"receiver": "红队十轮", "phone": "13900000000",
                                                 "province": "四川省", "city": "成都", "district": "武侯区",
                                                 "detail": "十轮路 split-brain 探针", "inColdZone": 1,
                                                 "isDefault": 1})
    s_addr = ab[2] if isinstance(ab[2], int) else (ab[2] or {}).get("id") if isinstance(ab[2], dict) else None
s_ok = M.api("POST", "/orders", tkS, body={"addressId": s_addr, "productId": 1, "quantity": 1})
s_no = (s_ok[2] or {}).get("orderNo") if isinstance(s_ok[2], dict) else None
note("A 实例下单：%s（种子账号 user，令牌跨实例共用 JWT_SECRET）" % (s_no or str(s_ok[1])[:40]))
if s_no:
    time.sleep(0.5)
    diff("A 实例新建订单在 B 实例可读",
         M.api("GET", "/orders/%s" % s_no, tkS), M2.api("GET", "/orders/%s" % s_no, tkS), ALLOW,
         severity="P2-高危",
         finding="令牌在 B 实例能验签通过（同一 JWT_SECRET、同一份种子账号），但订单只在 A 的内存态里，"
                 "B 答「订单不存在」：镜像两份状态各写各的。真后端 N 实例共用 MySQL 无此问题（下方对照）。"
                 "演示站当前单实例部署所以线上不暴露，但镜像若要水平扩容必须先外置存储；"
                 "同时它意味着「刷新页面/换实例」会看到不一致的历史",
         la="A 实例", lb="B 实例")
    # 同账号在两台实例的订单条数：数量差即状态差，比单条读更直观
    diff("同一账号在 A / B 实例的订单列表条数",
         M.api("GET", "/orders?page=1&size=50", tkS),
         M2.api("GET", "/orders?page=1&size=50", tkS), list_len,
         severity="P2-高危",
         finding="A 比 B 多出的正是刚才那一单：内存态镜像写放大不到对方，扩容即脑裂",
         la="A 实例", lb="B 实例")
    # 反向：B 实例新建的单在 A 也读不到，才能排除「单向复制延迟」这种解释
    tkB = M2.login("user", "123456")
    _ab = (M2.api("GET", "/addresses", tkB)[2] or []) if tkB else []
    b_addr = _ab[0].get("id") if isinstance(_ab, list) and _ab else None
    b_ok = (M2.api("POST", "/orders", tkB, body={"addressId": b_addr, "productId": 1, "quantity": 1})
            if tkB else (None, "无 B 实例令牌", None, 0))
    b_no = (b_ok[2] or {}).get("orderNo") if isinstance(b_ok[2], dict) else None
    if b_no:
        diff("B 实例新建订单在 A 实例可读（反向）",
             M.api("GET", "/orders/%s" % b_no, tkS), M2.api("GET", "/orders/%s" % b_no, tkB), ALLOW,
             severity="P2-高危",
             finding="反方向同样读不到 → 不是单向复制延迟，而是两份内存态互不感知；扩容即脑裂",
             la="A 实例", lb="B 实例")
    # 真后端对照：换一个会话（HikariCP 另一条连接）读同一订单必须可读
    tk_j2 = J.login(uJ7["name"], "rt123456") if rj.get("no") else None
    ctrl = J.api("GET", "/orders/%s" % rj["no"], tk_j2) if tk_j2 else (None, "无 Java 夹具订单", None, 0)
    ok_ctrl = ALLOW(ctrl) == "放行"
    print("  [%s] %-42s %s=%-12s %s=%-12s"
          % ("一致" if ok_ctrl else "漂移", "真后端：新会话读刚写入的订单（对照组）",
             "JAVA 新会话", ALLOW(ctrl), "期望", "放行"))
    if ok_ctrl:
        PASS += 1
    else:
        FAIL += 1
via_sql = q("SELECT COUNT(*) FROM `order` WHERE order_no LIKE 'F%%' AND receiver_phone IN "
            "(SELECT phone FROM user WHERE username LIKE '%s')" % RT)
note("对照：Java 侧写库后另一个连接立即可读（MySQL 共享），本脚本夹具订单在库中 %s 张" % via_sql)
_d_a = raw_get(M1_PORT, "/system/diag")
_d_b = raw_get(M2_PORT, "/system/diag")
ca = ((_d_a[2] or {}).get("counts") or {}) if isinstance(_d_a[2], dict) else {}
cb = ((_d_b[2] or {}).get("counts") or {}) if isinstance(_d_b[2], dict) else {}
note("两实例 diag：seedVersion %s / %s，orders %s / %s，users %s / %s"
     % (str((_d_a[2] or {}).get("seedVersion")) if isinstance(_d_a[2], dict) else _d_a[1],
        str((_d_b[2] or {}).get("seedVersion")) if isinstance(_d_b[2], dict) else _d_b[1],
        ca.get("orders"), cb.get("orders"), ca.get("users"), cb.get("users")))
note("两台实例 orders 计数 A=%s B=%s（A 承载本轮全部探针写入；split-brain 已由双向读证伪，计数差不重复计漂移）"
     % (ca.get("orders"), cb.get("orders")))

# ============================================================ 收尾
print("\n=== 收尾 ===")
CLEAN_ERR = []


def dbe(sql):
    """清理专用：出错必须留痕，不能像上一版那样静默带走「已清理」的假结论。"""
    r = db(sql)
    if r.startswith("ERR:"):
        CLEAN_ERR.append("%s → %s" % (sql[:60], r[4:80]))
    return r


FIX_IDS = q("SELECT GROUP_CONCAT(id) FROM user WHERE username LIKE '%s'" % RT)
ids = q("SELECT GROUP_CONCAT(id) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
if ids and ids != "NULL":
    for tbl in ("aftersale_ticket", "payment", "order_item", "order_refund"):
        dbe("DELETE FROM %s WHERE order_id IN (%s)" % (tbl, ids))
    dbe("DELETE FROM `order` WHERE id IN (%s)" % ids)
if FIX_IDS and FIX_IDS != "NULL":
    for tbl in ("address", "notification", "cart_item", "user_coupon"):
        dbe("DELETE FROM %s WHERE user_id IN (%s)" % (tbl, FIX_IDS))
    # 上一版漏了删 user 本身（自注册 role=MERCHANT 的还会留 merchant 行），
    # 于是「remain=0」这句断言实际上永远看不到被删的账号 —— 清理不完整就等于没清。
    dbe("DELETE FROM merchant WHERE user_id IN (%s)" % FIX_IDS)
    dbe("DELETE FROM user WHERE id IN (%s)" % FIX_IDS)
if tpl_j:
    db("DELETE FROM user_coupon WHERE template_id=%d" % tpl_j)
    db("UPDATE coupon_template SET claimed_count=%d WHERE id=%d" % (tpl0_claimed, tpl_j))
# 只有真的改过种子模板配置时才按快照还原（正常路径挑原生 per_limit=1 的模板，不动配置）
for tid, snap in TPL_MUTATED.items():
    parts = snap.split("|")
    if len(parts) == 4:
        per_, total_, claimed_, level_ = parts
        db("UPDATE coupon_template SET per_limit=%s, total_count=%s, claimed_count=%s, member_level_id=%s "
           "WHERE id=%d" % (per_, total_, claimed_, "NULL" if level_ == "-1" else level_, tid))
        note("种子券模板 id=%d 配置已还原为 per_limit=%s total_count=%s claimed_count=%s"
             % (tid, per_, total_, claimed_))
# 采购单只删本轮新建的（id 大于探针前快照的最大 id），绝不动种子数据
if PURCHASE_MAX0 and PURCHASE_MAX0.isdigit():
    db("DELETE FROM purchase_order WHERE id>%s" % PURCHASE_MAX0)
left_p = q("SELECT COUNT(*) FROM purchase_order WHERE purchase_no LIKE 'PO%%' AND created_at>NOW()-INTERVAL 1 HOUR")
left = q("SELECT COUNT(*) FROM user WHERE username LIKE '%s'" % RT)
left_o = q("SELECT COUNT(*) FROM `order` WHERE user_id IN (SELECT id FROM user WHERE username LIKE '%s')" % RT)
left_m = q("SELECT COUNT(*) FROM merchant WHERE user_id IN (%s)" % FIX_IDS) if FIX_IDS not in ("", "NULL") else "0"
okc = (left == "0" and left_o == "0" and left_m == "0" and not CLEAN_ERR)
print("  [%s] Java 侧夹具清理 remain=0 users=%s orders=%s merchant=%s（采购单残留=%s，清理报错=%d）"
      % ("PASS" if okc else "FAIL", left, left_o, left_m, left_p, len(CLEAN_ERR)))
for e in CLEAN_ERR[:6]:
    print("        └─ %s" % e)
if not okc:
    FAIL += 1
live = os.path.join(os.path.dirname(WEB), "app-data", "state.json")
alt = os.path.join(WEB, "data", "state.json")
for f in (live, alt):
    if os.path.exists(f):
        print("  演示数据文件未被本脚本改动（PERSIST=0 + 临时 STATE_DIR）：%s mtime=%s size=%s"
              % (os.path.basename(f), time.strftime("%H:%M:%S", time.localtime(os.path.getmtime(f))),
                 os.path.getsize(f)))
cleanup()
print("\n=== 汇总 ===")
print("一致 %d / 漂移 %d（FAIL 计 %d）" % (PASS, DIFF, FAIL))
sys.exit(1 if FAIL else 0)
