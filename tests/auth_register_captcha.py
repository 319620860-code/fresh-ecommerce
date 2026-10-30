#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鲜达生鲜 · 注册与验证码 专项接口端到端测试（零依赖，仅用标准库）。

覆盖
----
- 消费者注册 / 商家入驻注册（含自动建店铺）
- 注册参数校验：重复用户名、用户名过短、密码过短、非法手机号
- 验证码发送：演示模式返回明文 + 脱敏手机号 + 有效期
- 验证码登录：正确码放行、错误码拒绝
- 验证码登录即注册：未注册手机号首次验证通过自动建号、二次登录不再重复建号
- 验证码找回密码：改密后旧密码失效、新密码可登录
- 手机号绑定：未填手机号注册 → 绑定成功 → 档案回显；占用/重复绑定被拒
- 同密码拦截：找回密码 / 修改密码时新旧密码相同一律拒绝
- 验证码场景手机号格式校验

输出格式与 api_e2e.py 完全一致（【分组】 + PASS/FAIL 行，带 ANSI 色码），
可直接追加 / 合并进 docs/test-report/latest/api_e2e.log，被 gen_test_report.py 解析。

运行
----
    python tests/auth_register_captcha.py
    BASE=http://localhost:8081 python tests/auth_register_captcha.py

前置
----
后端已启动（默认 8081），本机 mysql 客户端可用（用于测试后清理落库用户）。
测试全程使用 `rg_` 前缀的唯一用户名与唯一手机号，结束前删除，不污染演示数据。
"""
import json
import os
import subprocess
import urllib.error
import urllib.request

BASE = os.environ.get("BASE", "http://localhost:8081")
API = BASE + os.environ.get("API_PREFIX", "/api")
MYSQL = os.environ.get("MYSQL", "mysql -uroot -p123456 --default-character-set=utf8 fresh_ecommerce")
# 镜像（web-preview）是内存态，没有 MySQL 落库可查：MIRROR=1 时跳过 Java 专属的 DB 断言
MIRROR = os.environ.get("MIRROR") == "1"

PASS = FAIL = 0


def req(method, path, token=None, body=None):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    r = urllib.request.Request(API + path, data=data, method=method)
    r.add_header("Content-Type", "application/json")
    if token:
        r.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(r, timeout=20) as x:
            return json.loads(x.read().decode("utf-8")), x.status
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", "ignore")
        try:
            return json.loads(raw), e.code
        except Exception:
            return {"raw": raw[:200]}, e.code
    except Exception as e:
        return {"raw": str(e)}, 0


def db(sql):
    try:
        out = subprocess.run(MYSQL.split() + ["-N", "-e", sql], capture_output=True, timeout=20)
        return out.stdout.decode("utf-8", "ignore").strip()
    except Exception:
        return ""


def check(name, cond, detail=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  \033[32mPASS\033[0m  %-46s %s" % (name, detail))
    else:
        FAIL += 1
        print("  \033[31mFAIL\033[0m  %-46s %s" % (name, detail))


def group(title):
    print("\n" + "=" * 92)
    print("【%s】" % title)


def main():
    print("=" * 92)
    print("鲜达生鲜 · 注册与验证码 专项 E2E  BASE=%s  API=%s" % (BASE, API))

    created_user_ids = []
    created_phones = []

    try:
        # ============================================================
        group("认证·注册与验证码")
        # ---------- 注册：消费者 ----------
        u_name = "rg_user_001"
        u_phone = "13900000001"
        u_pwd = "oldpass1"
        r, _ = req("POST", "/auth/register", body={
            "username": u_name, "nickname": "注册测试员", "phone": u_phone,
            "role": "USER", "password": u_pwd
        })
        uid = (r.get("data") if isinstance(r.get("data"), int) else None)
        check("消费者注册成功", r.get("code") == 200 and isinstance(uid, int), "uid=%s" % uid)
        if isinstance(uid, int):
            created_user_ids.append(uid)
            created_phones.append(u_phone)
            if not MIRROR:
                real_uid = db("SELECT id FROM user WHERE username='%s'" % u_name)
                check("注册落库（user 表存在）", real_uid.strip() == str(uid), "db=%s" % real_uid.strip())

        # ---------- 注册：商家入驻（自动建店铺） ----------
        m_name = "rg_shop_001"
        m_phone = "13900000002"
        m_pwd = "shoppwd1"
        m_shop = "测试生鲜店铺"
        r, _ = req("POST", "/auth/register", body={
            "username": m_name, "nickname": "商家测试", "phone": m_phone,
            "role": "MERCHANT", "shopName": m_shop, "password": m_pwd
        })
        mid = (r.get("data") if isinstance(r.get("data"), int) else None)
        check("商家入驻注册成功", r.get("code") == 200 and isinstance(mid, int), "uid=%s" % mid)
        if isinstance(mid, int):
            created_user_ids.append(mid)
            created_phones.append(m_phone)
            if not MIRROR:
                shop = db("SELECT COUNT(*) FROM merchant WHERE user_id=%s" % mid)
                check("入驻自动创建店铺档案", shop.strip() == "1", "cnt=%s" % shop.strip())

        # ---------- 注册参数校验 ----------
        r, _ = req("POST", "/auth/register", body={
            "username": u_name, "role": "USER", "password": "another1"
        })
        check("重复用户名被拒绝", r.get("code") != 200, "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/register", body={
            "username": "ab", "role": "USER", "password": "valid12"
        })
        check("用户名过短（2 位）被拒绝", r.get("code") != 200, "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/register", body={
            "username": "rg_short_pwd", "role": "USER", "password": "123"
        })
        check("密码过短（3 位）被拒绝", r.get("code") != 200, "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/register", body={
            "username": "rg_badphone", "phone": "123", "role": "USER", "password": "valid12"
        })
        check("非法手机号格式被拒绝", r.get("code") != 200, "code=%s" % r.get("code"))

        # ---------- 验证码发送（演示模式返回明文） ----------
        r, _ = req("POST", "/auth/sms/send", body={"phone": u_phone, "scene": "LOGIN"})
        d = r.get("data") or {}
        code = d.get("code")
        check("验证码发送成功", r.get("code") == 200 and bool(code), "code=%s" % code)
        check("返回脱敏手机号（138****0001）", "****" in (d.get("phone") or "") and d.get("phone") != u_phone,
              "phone=%s" % d.get("phone"))
        check("返回有效期 300s", d.get("expireSeconds") == 300, "expire=%s" % d.get("expireSeconds"))

        # ---------- 演示模式特权账号禁走短信免密（验证码回显=知道手机号即接管） ----------
        admin_phone = db("SELECT phone FROM user WHERE role='ADMIN' AND phone IS NOT NULL LIMIT 1").strip()
        if admin_phone:
            r, _ = req("POST", "/auth/sms/send", body={"phone": admin_phone, "scene": "LOGIN"})
            check("演示模式拒绝管理员手机号短信登录", r.get("code") != 200, "code=%s msg=%s"
                  % (r.get("code"), r.get("message")))
            r, _ = req("POST", "/auth/sms/send", body={"phone": admin_phone, "scene": "RESET"})
            check("演示模式拒绝管理员手机号找回密码", r.get("code") != 200, "code=%s" % r.get("code"))
        else:
            check("演示模式拒绝管理员手机号短信登录", False, "未取到管理员手机号")

        # ---------- 验证码登录：成功 ----------
        r, _ = req("POST", "/auth/sms/login", body={"phone": u_phone, "code": code})
        check("验证码登录成功（返回令牌）", r.get("code") == 200 and bool((r.get("data") or {}).get("token")),
              "token?=%s" % bool((r.get("data") or {}).get("token")))

        # ---------- 验证码登录：错误码被拒 ----------
        r, _ = req("POST", "/auth/sms/login", body={"phone": u_phone, "code": "000000"})
        check("验证码错误被拒绝", r.get("code") != 200, "code=%s" % r.get("code"))

        # ---------- 验证码场景非法手机号被拒 ----------
        r, _ = req("POST", "/auth/sms/send", body={"phone": "abc", "scene": "LOGIN"})
        check("验证码发送·非法手机号被拒", r.get("code") != 200, "code=%s" % r.get("code"))

        # ---------- 验证码找回密码 ----------
        r, _ = req("POST", "/auth/sms/send", body={"phone": u_phone, "scene": "RESET"})
        reset_code = (r.get("data") or {}).get("code")
        check("找回密码·验证码发送成功", r.get("code") == 200 and bool(reset_code), "code=%s" % reset_code)
        r, _ = req("POST", "/auth/sms/reset", body={
            "phone": u_phone, "code": reset_code, "newPassword": "newpass1"
        })
        check("找回密码·重置成功", r.get("code") == 200, "code=%s" % r.get("code"))

        # 验证改密生效：新密码可登录、旧密码失效
        r, _ = req("POST", "/auth/login", body={"username": u_name, "password": "newpass1"})
        check("改密后·新密码可登录", bool((r.get("data") or {}).get("token")), "code=%s" % r.get("code"))
        r, _ = req("POST", "/auth/login", body={"username": u_name, "password": u_pwd})
        check("改密后·旧密码已失效", r.get("code") != 200, "code=%s" % r.get("code"))

        # ============================================================
        group("认证·验证码登录即注册")
        # ---------- 未注册手机号首次验证码登录：自动建号 ----------
        auto_phone = "13911112222"
        r, _ = req("POST", "/auth/sms/send", body={"phone": auto_phone, "scene": "LOGIN"})
        auto_code = (r.get("data") or {}).get("code")
        check("自动注册·验证码发送成功", r.get("code") == 200 and bool(auto_code), "code=%s" % auto_code)
        r, _ = req("POST", "/auth/sms/login", body={"phone": auto_phone, "code": auto_code})
        d = r.get("data") or {}
        check("自动注册·登录成功并返回令牌", r.get("code") == 200 and bool(d.get("token")),
              "token?=%s" % bool(d.get("token")))
        check("自动注册·返回 registered 标记", d.get("registered") is True, "registered=%s" % d.get("registered"))
        auto_name = d.get("generatedUsername") or ""
        check("自动注册·返回生成的账号名", bool(auto_name), "name=%s" % auto_name)
        auto_uid = "" if MIRROR else db("SELECT id FROM user WHERE phone='%s' AND role='USER'" % auto_phone).strip()
        if not MIRROR:
            check("自动注册·落库为消费者账号", auto_uid.isdigit(), "db_uid=%s" % auto_uid)
        if auto_uid.isdigit():
            created_user_ids.append(int(auto_uid))
        # 手机号未注册也允许登录进入主流程，不再报「该手机号未注册」
        check("自动注册·不再提示未注册", "未注册" not in json.dumps(r, ensure_ascii=False), "")

        # ---------- 同一手机号第二次验证码登录：不重复建号 ----------
        r, _ = req("POST", "/auth/sms/send", body={"phone": auto_phone, "scene": "LOGIN"})
        auto_code2 = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/sms/login", body={"phone": auto_phone, "code": auto_code2})
        d2 = r.get("data") or {}
        check("二次登录·成功", r.get("code") == 200 and bool(d2.get("token")), "code=%s" % r.get("code"))
        check("二次登录·不再重复注册", d2.get("registered") is not True, "registered=%s" % d2.get("registered"))
        if not MIRROR:
            cnt = db("SELECT COUNT(*) FROM user WHERE phone='%s'" % auto_phone).strip()
            check("二次登录·账号仍只有 1 个", cnt == "1", "cnt=%s" % cnt)

        # ============================================================
        group("认证·手机绑定与同密码拦截")
        # ---------- 注册不填手机号（手机号可选） ----------
        np_name = "rg_nophone_001"
        np_pwd = "npass123"
        r, _ = req("POST", "/auth/register", body={
            "username": np_name, "role": "USER", "password": np_pwd
        })
        np_uid = r.get("data") if isinstance(r.get("data"), int) else None
        check("注册·未填手机号成功（手机号可选）", r.get("code") == 200 and isinstance(np_uid, int),
              "uid=%s" % np_uid)
        if isinstance(np_uid, int):
            created_user_ids.append(np_uid)

        r, _ = req("POST", "/auth/login", body={"username": np_name, "password": np_pwd})
        np_token = (r.get("data") or {}).get("token")
        check("无手机号账号可正常登录", bool(np_token), "")

        # ---------- 绑定手机号 ----------
        np_phone = "13933334444"
        r, _ = req("POST", "/auth/sms/send", token=np_token, body={"phone": np_phone, "scene": "BIND"})
        bind_code = (r.get("data") or {}).get("code")
        check("绑定手机·验证码发送成功", r.get("code") == 200 and bool(bind_code), "code=%s" % bind_code)

        r, _ = req("POST", "/auth/phone/bind", token=np_token, body={"phone": np_phone, "code": "000000"})
        check("绑定手机·错误验证码被拒", r.get("code") != 200, "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/phone/bind", token=np_token, body={"phone": np_phone, "code": bind_code})
        check("绑定手机·绑定成功", r.get("code") == 200 and (r.get("data") or {}).get("bound") is True,
              "code=%s" % r.get("code"))

        r, _ = req("GET", "/auth/profile", token=np_token)
        check("绑定后·档案返回新手机号", (r.get("data") or {}).get("phone") == np_phone,
              "phone=%s" % (r.get("data") or {}).get("phone"))

        # ---------- 绑定他人已占用的手机号 → 拒绝 ----------
        occ_phone = "13800000003"  # 演示账号 user 的手机号
        r, _ = req("POST", "/auth/sms/send", token=np_token, body={"phone": occ_phone, "scene": "BIND"})
        occ_code = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/phone/bind", token=np_token, body={"phone": occ_phone, "code": occ_code})
        check("绑定他人已占用手机号被拒", r.get("code") != 200, "code=%s" % r.get("code"))

        # ---------- 重复绑定同一手机号 → 拒绝 ----------
        r, _ = req("POST", "/auth/sms/send", token=np_token, body={"phone": np_phone, "scene": "BIND"})
        dup_code = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/phone/bind", token=np_token, body={"phone": np_phone, "code": dup_code})
        check("重复绑定同一手机号被拒", r.get("code") != 200, "code=%s" % r.get("code"))

        # ---------- 找回密码：新旧密码相同被拒 ----------
        r, _ = req("POST", "/auth/sms/send", body={"phone": np_phone, "scene": "RESET"})
        same_code = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/sms/reset", body={
            "phone": np_phone, "code": same_code, "newPassword": np_pwd
        })
        check("找回密码·新旧密码相同被拒", r.get("code") != 200 and "相同" in json.dumps(r, ensure_ascii=False),
              "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/sms/send", body={"phone": np_phone, "scene": "RESET"})
        reset_code2 = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/sms/reset", body={
            "phone": np_phone, "code": reset_code2, "newPassword": "npnew456"
        })
        check("找回密码·改成不同新密码成功", r.get("code") == 200, "code=%s" % r.get("code"))
        r, _ = req("POST", "/auth/login", body={"username": np_name, "password": "npnew456"})
        check("找回后·新密码可登录", bool((r.get("data") or {}).get("token")), "code=%s" % r.get("code"))

        # ---------- 修改密码（登录态）：新旧密码相同被拒 ----------
        r, _ = req("POST", "/auth/login", body={"username": np_name, "password": "npnew456"})
        np_token2 = (r.get("data") or {}).get("token")
        r, _ = req("POST", "/auth/sms/send", token=np_token2, body={"phone": np_phone, "scene": "CHANGE"})
        chg_code = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/sms/change", token=np_token2, body={
            "code": chg_code, "newPassword": "npnew456"
        })
        check("修改密码·新旧密码相同被拒", r.get("code") != 200 and "相同" in json.dumps(r, ensure_ascii=False),
              "code=%s" % r.get("code"))

        r, _ = req("POST", "/auth/sms/send", token=np_token2, body={"phone": np_phone, "scene": "CHANGE"})
        chg_code2 = (r.get("data") or {}).get("code")
        r, _ = req("POST", "/auth/sms/change", token=np_token2, body={
            "code": chg_code2, "newPassword": "npnew789"
        })
        check("修改密码·改成不同新密码成功", r.get("code") == 200, "code=%s" % r.get("code"))
    finally:
        # ---------- 清理：删除测试落库用户与店铺，避免污染演示数据 ----------
        if created_user_ids:
            ids = ",".join(str(i) for i in created_user_ids)
            db("DELETE FROM merchant WHERE user_id IN (%s)" % ids)
            db("DELETE FROM user WHERE id IN (%s)" % ids)
            remain = db("SELECT COUNT(*) FROM user WHERE id IN (%s)" % ids)
            check("测试数据已清理（user 0 行）", remain.strip() == "0", "remain=%s" % remain.strip())

    print("\n结果：PASS=%d  FAIL=%d" % (PASS, FAIL))
    print("=" * 92)


if __name__ == "__main__":
    main()
    # 前置条件不满足时 main 会提前返回，不能因此按 0 退出（假绿）
    raise SystemExit(0 if FAIL == 0 else 1)
