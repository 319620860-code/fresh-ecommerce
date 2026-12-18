#!/usr/bin/env python3
"""鲜达生鲜 · 「节气秒杀来源（activity.source）」双侧回归。

为什么要有这一份：节气推荐采纳出来的活动要在商家「我的活动」里按 SOLAR 筛、在消费者商城里打
「节气」角标，两侧动作都只认 `source === 'solar-term'` 这一个字段。d18 之前它三侧不齐——
镜像把 source 存进内存并在商家列表透出，Java 的实体/VO/建表全没有，真后端上采纳请求带着
source 进来直接被丢掉。后来消费者端加「节气秒杀专场」页时，口径又翻了一次：
source 从「前台不外泄」改成「必须透出」，否则商城卡片认不出这是节气专场。
本文件把「写入→回显→筛选→前台透出→隔离→停用下架」整段在 Java 与镜像上跑同一套断言，
两侧必须给出同一答案，否则就是口径漂移。

覆盖
----
  I 采纳写入与回显：SECKILL/PRESALE 带 source 建活动，创建响应与商家列表都回显 source。
  J 时间入参口径：前端 el-date-picker 的 value-format 发 "YYYY-MM-DD HH:mm:ss"，接口调用方发
    ISO "YYYY-MM-DDTHH:mm:ss"，两侧后端都得收；乱写的日期时间照旧被拒（宽容不等于兜底）。
  K 自建与归一化：不传 source、传空串、传纯空格一律落为 null（两侧同口径，不是 '   '）；
    超长与非枚举取值（列是 varchar(20)、值域只有 solar-term）两侧都在边界被拒。
  L 改期不丢来源：PUT 只改标题/排期，source 必须还在；PUT 里塞 source=xxx 也不许改来源。
  M 前台透出与专场接口：/api/seckills 行带 source（卡片角标依据，自建场是 null）；
    /api/seckills/solar-term 免登录可读，页头按当天算出的节气上下文齐全，
    items 只收 source=solar-term 且不含已结束场次。
  N 跨商家隔离：admin 放行第二家店后，B 店列表里没有 A 店活动，B 改/停 A 的活动被归属校验拒掉。
  O 停用保来源 + 下架一致：软删后商家列表仍带 source；但前台秒杀列表、活动详情、节气专场
    三处必须同时消失（镜像此前漏了 status 过滤，停用场在演示站还能抢到）。
  P 埋点旁路：专场页会匿名上报 VIEW，真后端若在拦截器层回 401，前端会清登录态把访客从
    首页跳成登录页；钉「匿名 200 且不落库、登录 200 且按真实身份落库」。

运行
----
    # 真后端（隔离实例 + 克隆库）
    MODE=java  BASE=http://127.0.0.1:8091 MYSQL="mysql -uroot -p123456 fresh_ecommerce_rt14" \\
      python tests/solar_term_seckill_e2e.py
    # 演示镜像（PERSIST=0 的临时实例，别打 3000/3100 的演示口）
    MODE=node  BASE=http://127.0.0.1:3006 python tests/solar_term_seckill_e2e.py

MODE 缺省时按端口猜（3xx＝镜像，其余＝Java）。标 * 的三条判据只在 MODE=java 执行，
镜像为内存态没有 MySQL 可查，跑镜像那一侧会在汇总里打「注记」说明，不算漏跑。
"""
import datetime
import json
import os
import random
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE = os.environ.get("BASE") or os.environ.get("BASE_URL") or "http://127.0.0.1:8091"
API = BASE + os.environ.get("API_PREFIX", "/api")
MODE = (os.environ.get("MODE") or "").strip().lower()
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 fresh_ecommerce")
if not MODE:
    MODE = "node" if (":300" in BASE or ":31" in BASE) else "java"

SOLAR = "solar-term"
PASS = FAIL = 0
NOTE = []                       # 只在本侧成立的判据（另一侧结构上没有这个面），如实标注不静默
CREATED = []                    # 本套件建的活动 id，收尾清理


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=25) as x:
            return json.loads(x.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw)
        except Exception:
            return {"code": e.code, "message": raw[:160]}
    except Exception as e:
        return {"code": 0, "message": str(e)}


def db(sql):
    if MODE != "java":
        raise RuntimeError("db() 只在 MODE=java 下可用")
    out = subprocess.run(MYSQL.split() + ["-N", "--default-character-set=utf8", "-e", sql],
                         capture_output=True, timeout=30)
    if out.returncode != 0:
        raise RuntimeError("mysql 执行失败：%s\n%s" % (sql, out.stderr.decode("utf-8", "ignore")))
    return out.stdout.decode("utf-8", "ignore").strip()


def scalar(sql, default=""):
    v = db(sql)
    return v if v else default


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-52s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-52s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 100)
    print("【%s】" % title)


def login(username, password, role=None):
    b = {"username": username, "password": password}
    if role:
        b["role"] = role
    return (req("POST", "/auth/login", body=b).get("data") or {}).get("token")


def ts(offset_minutes=0, hours=0, days=0):
    t = datetime.datetime.now() + datetime.timedelta(minutes=offset_minutes, hours=hours, days=days)
    return t.strftime("%Y-%m-%d %H:%M:%S")


def act_row(rows, act_id, act_type):
    for r in rows:
        if r.get("id") == act_id and r.get("type") == act_type:
            return r
    return None


def create_activity(tok, act_type, product_id, source=None, title=None, extra=None):
    body = {"type": act_type, "productId": product_id,
            "title": title or "节气回归 %d" % random.randint(10000, 99999),
            "price": 9.90, "stock": 10, "limitPerUser": 2,
            "startTime": ts(60), "endTime": ts(0, hours=2)}
    if source is not None:
        body["source"] = source
    if act_type == "PRESALE":
        body["deliveryTime"] = ts(0, days=2)
    if extra:
        body.update(extra)
    return req("POST", "/merchant/activities", tok, body)


def merchant_list(tok):
    d = req("GET", "/merchant/activities", tok)
    rows = d.get("data")
    if isinstance(rows, dict):
        rows = rows.get("records") or rows.get("list") or []
    return rows if isinstance(rows, list) else []


def own_product(tok, used_ids):
    """翻页取本店在售商品：本店商品会随回归轮次越积越多，只取首屏会把可用行挤出结果集。"""
    for page in range(1, 6):
        d = req("GET", "/merchant/products?page=%d&size=100" % page, tok)
        data = d.get("data")
        rows = data.get("records") if isinstance(data, dict) else data
        for r in rows or []:
            if r.get("id") in used_ids:
                continue
            if r.get("status") == 1 and (r.get("stock") or 0) > 0:
                return r.get("id")
        if not rows or len(rows) < 100:
            break
    return None


def main():
    print("\n" + "#" * 100)
    print("# 节气秒杀来源双侧回归  模式=%s  目标=%s" % (MODE, API))
    print("#" * 100)

    shop_tok = login("shop", "123456", "MERCHANT")
    check("登录商家 shop（A 店）", bool(shop_tok))
    if not shop_tok:
        print("\n前置不足：A 店商家登录失败，整套判据无法执行")
        return 1

    used = set()
    pid_a = own_product(shop_tok, used)
    used.add(pid_a)
    pid_a2 = own_product(shop_tok, used)
    used.add(pid_a2)
    check("A 店取到两个在售商品做夹具", bool(pid_a and pid_a2),
          "productIds=%s/%s" % (pid_a, pid_a2))
    if not (pid_a and pid_a2):
        print("\n前置不足：A 店在售商品夹具不够，整套判据无法执行")
        return 1

    # ================================================================
    group("I 采纳写入与回显（source 全链路）")
    r1 = create_activity(shop_tok, "SECKILL", pid_a, source=SOLAR)
    v1 = r1.get("data") or {}
    sid = v1.get("id")
    if sid:
        CREATED.append(("SECKILL", sid))
    check("采纳为节气秒杀（POST 带 source=solar-term）成功",
          r1.get("code") == 200 and sid, r1.get("message") or "id=%s" % sid)
    check("创建响应回显 source=solar-term", v1.get("source") == SOLAR,
          "resp.source=%r" % v1.get("source"))
    check("创建响应带 source 这个键（前端角标依赖）", "source" in v1, sorted(v1.keys())[:8].__str__())

    rows = merchant_list(shop_tok)
    row1 = act_row(rows, sid, "SECKILL")
    check("本店活动列表出现这场节气秒杀", bool(row1), "列表 %d 行" % len(rows))
    check("列表行的 source=solar-term（SOLAR 页签筛选依据）",
          bool(row1) and row1.get("source") == SOLAR, (row1 or {}).get("source"))

    # 前端 ActivityMine.vue 的 SOLAR 判据：type==='SECKILL' && source==='solar-term'
    solar_ids = [x.get("id") for x in rows if x.get("type") == "SECKILL" and x.get("source") == SOLAR]
    check("按前端 SOLAR 规则筛，本活动在结果集里", sid in solar_ids, "命中 %d 行" % len(solar_ids))

    r2 = create_activity(shop_tok, "PRESALE", pid_a2, source=SOLAR)
    v2 = r2.get("data") or {}
    psid = v2.get("id")
    if psid:
        CREATED.append(("PRESALE", psid))
    check("预售采纳也写 source（presale_activity.source 生效）",
          r2.get("code") == 200 and v2.get("source") == SOLAR,
          r2.get("message") or "id=%s source=%r" % (psid, v2.get("source")))
    prow = act_row(merchant_list(shop_tok), psid, "PRESALE")
    check("预售列表行同样带 source", bool(prow) and prow.get("source") == SOLAR,
          (prow or {}).get("source"))
    check("SOLAR 页签只看秒杀，预售不进结果集",
          psid not in [x.get("id") for x in merchant_list(shop_tok)
                       if x.get("type") == "SECKILL" and x.get("source") == SOLAR],
          "presaleId=%s" % psid)

    if MODE == "java":
        col = scalar("SELECT source FROM seckill_activity WHERE id=%s" % sid)
        pcol = scalar("SELECT source FROM presale_activity WHERE id=%s" % psid)
        check("MySQL 落库真值=solar-term（不是只在 VO 里造出来）",
              col == SOLAR and pcol == SOLAR, "seckill=%r presale=%r" % (col, pcol))
        lenok = scalar("SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                       "AND TABLE_NAME IN ('seckill_activity','presale_activity') AND COLUMN_NAME='source'")
        check("d18 迁移在库内到位（两张表都有 source 列）", lenok == "2", "列数=%s" % lenok)
        typ = scalar("SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                     "AND TABLE_NAME='seckill_activity' AND COLUMN_NAME='source'")
        check("列形态 varchar(20)（与 @Size(max=20) 校验对齐）", typ == "varchar(20)", typ)
    else:
        NOTE.append("MySQL 落库三条判据只适用 Java 侧；镜像为内存态，等价判据由列表回显覆盖")

    # ================================================================
    group("J 时间入参两种口径都得收（前端表单发空格式，接口/镜像发 ISO 式）")
    r_iso = create_activity(shop_tok, "SECKILL", pid_a, source=SOLAR,
                            extra={"startTime": ts(60).replace(" ", "T"),
                                   "endTime": ts(0, hours=2).replace(" ", "T")})
    v_iso = r_iso.get("data") or {}
    if v_iso.get("id"):
        CREATED.append(("SECKILL", v_iso.get("id")))
    check("ISO 式（T 分隔）起止时间被收", r_iso.get("code") == 200 and v_iso.get("id"),
          r_iso.get("message") or "id=%s" % v_iso.get("id"))
    check("ISO 式建出来的活动也带 source", v_iso.get("source") == SOLAR,
          "source=%r" % v_iso.get("source"))
    r_bad = create_activity(shop_tok, "SECKILL", pid_a, source=SOLAR,
                            extra={"startTime": "明天下午三点", "endTime": ts(0, hours=2)})
    check("乱写的日期时间仍然被拒（宽容不等于兜底成当前时间）",
          r_bad.get("code") != 200, r_bad.get("message") or "")
    if r_bad.get("code") == 200:
        CREATED.append(("SECKILL", (r_bad.get("data") or {}).get("id")))
    check("上面这些活动全用前端表单口径建的（空格分隔起止时间）",
          r1.get("code") == 200 and r2.get("code") == 200,
          "startTime=%s" % ts(60))

    # ================================================================
    group("K 自建活动与来源归一化")
    r3 = create_activity(shop_tok, "SECKILL", pid_a)      # 不传 source
    v3 = r3.get("data") or {}
    mid3 = v3.get("id")
    if mid3:
        CREATED.append(("SECKILL", mid3))
    check("商家自建秒杀（不传 source）成功", r3.get("code") == 200 and mid3,
          r3.get("message") or "id=%s" % mid3)
    check("不传 source 时回显 null（不是字段缺失）", "source" in v3 and v3.get("source") is None,
          "resp.source=%r" % v3.get("source"))
    row3 = act_row(merchant_list(shop_tok), mid3, "SECKILL")
    check("自建活动在 SOLAR 页签里不出现",
          bool(row3) and row3.get("source") is None
          and mid3 not in [x.get("id") for x in merchant_list(shop_tok)
                           if x.get("type") == "SECKILL" and x.get("source") == SOLAR],
          (row3 or {}).get("source"))

    r4 = create_activity(shop_tok, "SECKILL", pid_a, source="")
    v4 = r4.get("data") or {}
    mid4 = v4.get("id")
    if mid4:
        CREATED.append(("SECKILL", mid4))
    check("空串 source 归一为 null", r4.get("code") == 200 and v4.get("source") is None,
          "id=%s source=%r" % (mid4, v4.get("source")))

    r5 = create_activity(shop_tok, "SECKILL", pid_a, source="   ")
    v5 = r5.get("data") or {}
    mid5 = v5.get("id")
    if mid5:
        CREATED.append(("SECKILL", mid5))
    check("纯空格 source 归一为 null（不存成 '   '）",
          r5.get("code") == 200 and v5.get("source") is None,
          "id=%s source=%r" % (mid5, v5.get("source")))

    r6 = create_activity(shop_tok, "SECKILL", pid_a, source="solar-term-超长超长超长超长超长超长超长")
    check("超长 source 两侧都在边界被拒（列是 varchar(20)，不拦会写出被截断的脏值）",
          r6.get("code") != 200 and "来源" in str(r6.get("message") or ""),
          "%s: code=%s msg=%s" % (MODE, r6.get("code"), str(r6.get("message") or "")[:40]))
    check("被拒的超长来源没有落成活动", r6.get("code") != 200, "code=%s" % r6.get("code"))
    if r6.get("code") == 200:
        CREATED.append(("SECKILL", (r6.get("data") or {}).get("id")))

    r7 = create_activity(shop_tok, "SECKILL", pid_a, source="self-made-tag")
    check("非枚举来源两侧都在边界被拒（角标/SOLAR 按字面量比对，放开自定义串等于让来源失去含义）",
          r7.get("code") != 200 and "来源" in str(r7.get("message") or ""),
          "%s: code=%s msg=%s" % (MODE, r7.get("code"), str(r7.get("message") or "")[:48]))
    if r7.get("code") == 200:
        CREATED.append(("SECKILL", (r7.get("data") or {}).get("id")))

    # ================================================================
    group("L 改期不丢来源，也不许借 PUT 改来源")
    put = req("PUT", "/merchant/activities/%s?type=SECKILL" % sid, shop_tok,
              {"type": "SECKILL", "productId": pid_a, "title": "节气回归·改期",
               "price": 8.80, "stock": 12, "startTime": ts(90), "endTime": ts(0, hours=3)})
    pv = put.get("data") or {}
    check("编辑节气秒杀成功", put.get("code") == 200 and bool(pv), put.get("message") or "")
    check("编辑响应仍带 source=solar-term", pv.get("source") == SOLAR, "resp.source=%r" % pv.get("source"))
    check("列表里 source 仍是 solar-term（改期不清来源）",
          (act_row(merchant_list(shop_tok), sid, "SECKILL") or {}).get("source") == SOLAR)

    put2 = req("PUT", "/merchant/activities/%s?type=SECKILL" % mid3, shop_tok,
               {"type": "SECKILL", "productId": pid_a, "title": "自建·试图冒领来源",
                "price": 8.80, "stock": 12, "startTime": ts(90), "endTime": ts(0, hours=3),
                "source": SOLAR})
    check("PUT 带 source 被忽略（采纳来源只能由创建写入）",
          put2.get("code") == 200
          and (act_row(merchant_list(shop_tok), mid3, "SECKILL") or {}).get("source") is None,
          "列表 source=%r msg=%s" % ((act_row(merchant_list(shop_tok), mid3, "SECKILL") or {}).get("source"),
                                     str(put2.get("message") or "")[:40]))

    # ================================================================
    group("M 消费者端：角标字段与节气专场接口")
    sk_list = req("GET", "/seckills")
    sk_rows = sk_list.get("data") or []
    mine = next((x for x in sk_rows if x.get("id") == sid), None)
    check("节气秒杀对前台可见（消费者看得到这场）", bool(mine),
          "共 %d 场，命中=%s" % (len(sk_rows), bool(mine)))
    # 口径变更（2026-11-02 消费者端加节气专场页）：source 从前台「不外泄」改成「必须透出」——
    # 商城卡片要认出这是节气专场，只能靠活动行的来源标记；标题商家可改，据标题判类会漂移。
    check("前台行透出 source=solar-term（卡片节气角标的唯一依据）",
          bool(mine) and mine.get("source") == SOLAR, "source=%r" % (mine or {}).get("source"))
    plain = next((x for x in sk_rows if x.get("id") == mid3), None)
    check("自建场次在前台是 source=null（不会误挂节气角标）",
          bool(plain) and plain.get("source") is None, "source=%r" % (plain or {}).get("source"))

    page = req("GET", "/seckills/solar-term")
    pg = page.get("data") or {}
    check("专场接口免登录可读", page.get("code") == 200, page.get("message") or "")
    check("页头上下文齐全（节气名/季节/主题/提示/下一个节气/主标题）",
          all(pg.get(k) for k in ("termName", "season", "seasonLabel", "theme", "tip",
                                  "nextTermName", "displayName")),
          json.dumps({k: pg.get(k) for k in ("termName", "seasonLabel", "nextTermName")}, ensure_ascii=False))
    check("主标题是「节气 · 主题」形态",
          pg.get("displayName") == "%s · %s" % (pg.get("termName"), pg.get("theme")),
          pg.get("displayName"))
    items = pg.get("items") or []
    check("专场只收 source=solar-term 的场次",
          bool(items) and all(x.get("source") == SOLAR for x in items), "%d 行" % len(items))
    check("专场不收已结束场次（页头当季节气不能配过期卡片）",
          all(x.get("activityStatus") != "ENDED" for x in items),
          " ".join(str(x.get("activityStatus")) for x in items[:6]))
    check("本场节气秒杀进了专场列表", any(x.get("id") == sid for x in items), "sid=%s" % sid)
    check("matchedCount 与 items 行数一致", pg.get("matchedCount") == len(items),
          "matched=%s items=%s" % (pg.get("matchedCount"), len(items)))
    check("专场卡片带抢购三要素（价格/库存/倒计时）",
          all(x.get("seckillPrice") is not None and x.get("remainSeconds") is not None
              and x.get("seckillStock") is not None for x in items),
          json.dumps({k: (items[0] or {}).get(k) for k in ("seckillPrice", "seckillStock", "remainSeconds")}
                     if items else {}, ensure_ascii=False))
    if MODE == "java":
        still = scalar("SELECT COUNT(*) FROM seckill_activity WHERE id=%s AND source='%s'" % (sid, SOLAR))
        check("前台投影没顺手把库里的真值抹掉", still == "1", "命中行=%s" % still)

    # ================================================================
    group("N 跨商家隔离：B 店看不到也改不了 A 店的节气活动")
    uname = "solarm%d" % random.randint(100000, 999999)
    phone = "139%08d" % random.randint(0, 99999999)
    # 注册口令须满足 RegisterForm 校验：8-20 位且同时含字母与数字（"123456" 会被拒）
    reg_pwd = "Solar1234"
    reg = req("POST", "/auth/register",
              body={"username": uname, "password": reg_pwd, "phone": phone, "role": "MERCHANT",
                    "shopName": "节气回归 B 店"})
    b_tok = login(uname, reg_pwd, "MERCHANT")
    check("B 店自助入驻账号建立并可登录", reg.get("code") == 200 and bool(b_tok),
          "user=%s" % uname)
    if not b_tok:
        print("\n前置不足：B 店账号未就绪，隔离组只能部分执行")
        NOTE.append("N 组未完成")
    else:
        admin_tok = login("admin", "123456")
        check("登录 admin（用于放开 B 店审核门槛）", bool(admin_tok))
        mresp = req("GET", "/admin/merchants?page=1&size=100", admin_tok)
        mrows = mresp.get("data")
        if isinstance(mrows, dict):
            mrows = mrows.get("records") or mrows.get("list") or []
        bm = next((x for x in (mrows or []) if x.get("username") == uname), None)
        check("后台按用户名定位到 B 店 merchant 记录", bool(bm),
              "merchantId=%s" % (bm or {}).get("id"))
        if bm:
            # 平台审核新增「门店主数据校验」：B 店为自助注册夹具，需先补齐坐标/营业时段/配送半径
            # （否则 COORD_MISSING 等阻断项会拒绝审核通过）。仅作用于本次一次性测试店铺。
            db("UPDATE merchant SET latitude=30.65, longitude=104.06, half_hour_enabled=1, "
               "business_start='08:00', business_end='22:00', delivery_radius_km=8 "
               "WHERE id=%s" % bm.get("id"))
            aud = req("PUT", "/admin/merchants/%s/audit?action=approve&remark=%s"
                      % (bm.get("id"), urllib.parse.quote("回归放行")), admin_tok, body={})
            check("admin 放行 B 店（不放行的话下面全被审核门槛挡住，隔离判据是假的）",
                  aud.get("code") == 200, aud.get("message") or "")
            b_resp = req("GET", "/merchant/activities", b_tok)
            b_rows = b_resp.get("data") or []
            check("B 店进入商家态（列表接口 200，而不是「尚未通过审核」）",
                  b_resp.get("code") == 200, b_resp.get("message") or "%d 行" % len(b_rows))
            check("B 店列表里没有 A 店的节气秒杀",
                  not act_row(b_rows, sid, "SECKILL") and sid not in [x.get("id") for x in b_rows],
                  "A 侧 id=%s" % sid)
            hijack = req("PUT", "/merchant/activities/%s?type=SECKILL" % sid, b_tok,
                         {"type": "SECKILL", "productId": pid_a, "title": "B 店越权改名",
                          "price": 1.00, "stock": 1, "startTime": ts(60), "endTime": ts(0, hours=2)})
            check("B 店改 A 店活动被拒（拒因是归属校验，不是审核门槛）",
                  hijack.get("code") != 200 and "审核" not in str(hijack.get("message") or ""),
                  hijack.get("message") or "")
            check("被拒后 A 店活动 title 与 source 都没被动过",
                  (act_row(merchant_list(shop_tok), sid, "SECKILL") or {}).get("source") == SOLAR
                  and (act_row(merchant_list(shop_tok), sid, "SECKILL") or {}).get("title") == "节气回归·改期",
                  json.dumps({k: (act_row(merchant_list(shop_tok), sid, "SECKILL") or {}).get(k)
                              for k in ("title", "source")}, ensure_ascii=False))
            delr = req("DELETE", "/merchant/activities/%s?type=SECKILL" % sid, b_tok)
            check("B 店停 A 店活动被拒", delr.get("code") != 200, delr.get("message") or "")

    # ================================================================
    group("O 停用后仍保留来源（治理侧要能追溯当初是谁采纳的）")
    off = req("DELETE", "/merchant/activities/%s?type=SECKILL" % sid, shop_tok)
    check("A 店自停节气秒杀成功", off.get("code") == 200, off.get("message") or "")
    nrow = act_row(merchant_list(shop_tok), sid, "SECKILL")
    check("停用记录仍在列表内且 status=0", bool(nrow) and nrow.get("status") == 0,
          (nrow or {}).get("status"))
    check("停用记录保留 source=solar-term", bool(nrow) and nrow.get("source") == SOLAR,
          (nrow or {}).get("source"))
    # 停用 = 商家收回上架权。前台三处必须同时消失：秒杀列表、活动详情、节气专场。
    # 此前镜像漏了 status 过滤（Java 的 listActivities 一直有），停用场在演示站仍能被抢到。
    after_sk = [x for x in (req("GET", "/seckills").get("data") or []) if x.get("id") == sid]
    check("停用后不再出现在前台秒杀列表（两侧同口径）", not after_sk,
          "残留 %d 行" % len(after_sk))
    after_pg = [x for x in ((req("GET", "/seckills/solar-term").get("data") or {}).get("items") or [])
                if x.get("id") == sid]
    check("停用后不再出现在节气专场", not after_pg, "残留 %d 行" % len(after_pg))
    detail = req("GET", "/seckills/%s" % sid)
    check("停用后活动详情不可读", detail.get("code") != 200, detail.get("message") or "")

    # ================================================================
    group("P 专场页的埋点旁路（访客不能被自己的埋点踢到登录页）")
    src_tag = "solar-e2e-%d" % random.randint(100000, 999999)
    anon = req("POST", "/behaviors", None, {"productId": pid_a, "type": "VIEW", "source": src_tag})
    check("未登录上报埋点返回 200（不是 401）", anon.get("code") == 200,
          "%s: code=%s msg=%s" % (MODE, anon.get("code"), str(anon.get("message") or "")[:40]))
    user_tok = login("user", "123456")
    authed = req("POST", "/behaviors", user_tok, {"productId": pid_a, "type": "CLICK", "source": src_tag})
    check("登录用户上报埋点返回 200", bool(user_tok) and authed.get("code") == 200,
          authed.get("message") or "")
    if MODE == "java":
        uid = scalar("SELECT id FROM user WHERE username='user'") or "?"
        # 埋点按 (用户, 商品, 类型) 有 5 分钟去重窗（BehaviorServiceImpl.DEDUP_MINUTES），
        # 连跑时后一轮不会新增行。所以判据只看两件事：匿名那条绝不落库、
        # 登录这条能以真实身份查到行（本轮新增或上一轮去重胜出者都算归属生效）。
        null_rows = scalar("SELECT COUNT(*) FROM user_behavior WHERE user_id IS NULL AND source='%s'" % src_tag, "0")
        mine_rows = scalar("SELECT COUNT(*) FROM user_behavior WHERE user_id=%s AND product_id=%d "
                           "AND behavior_type='CLICK'" % (uid, int(pid_a)), "0")
        check("匿名上报没有落成无主行（user_id 不为空的行才允许存在）",
              null_rows == "0", "NULL 归属行=%s" % null_rows)
        check("登录上报按真实身份落库（可选登录拦截器生效，不是被匿名吞掉）",
              int(mine_rows) >= 1, "user=%s 命中 %s 行" % (uid, mine_rows))
    else:
        NOTE.append("埋点归属的落库判据只适用 Java 侧（镜像无 SQL）；本侧以上报 200 为限")

    # ================================================================
    if NOTE:
        print("\n" + "-" * 100)
        for n in NOTE:
            print("  注记  %s" % n)

    print("\n" + "=" * 100)
    print("汇总  PASS %d / FAIL %d   （模式=%s  目标=%s）" % (PASS, FAIL, MODE, API))
    return 0 if FAIL == 0 else 1


def cleanup():
    if MODE == "java":
        for act_type, act_id in CREATED:
            if not act_id:
                continue
            table = "seckill_activity" if act_type == "SECKILL" else "presale_activity"
            try:
                db("DELETE FROM %s WHERE id=%s" % (table, act_id))
            except Exception as e:
                print("清理 %s#%s 失败（不影响判据）：%s" % (table, act_id, e))
    elif MODE == "node":
        pass


if __name__ == "__main__":
    try:
        sys.exit(main())
    finally:
        cleanup()
