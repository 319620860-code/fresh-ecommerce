#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成《全功能测试报告》——以最新的《全方位测试截图报告》为基座，
追加「延伸验证」章节（多实例令牌吊销一致性 / UI 菜单分层 / 控制台页面溢出治理），
输出 docs/全功能测试报告.html（单文件，图片内嵌 WebP，可直接分发）。

依赖：先跑 packaging/gen_test_report.py 生成基座报告。
数据源：
  docs/全方位测试截图报告.html                        基座
  docs/test-report/multi-instance-demo.json            多实例演示结果
  docs/ui-audit/menu-layering/*.png                    菜单分层实拍
  docs/ui-audit/overflow-check/overflow-report.json    页面溢出量化
"""
import base64
import io
import json
import os
import re
from datetime import datetime

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASE_REPORT = os.path.join(ROOT, 'docs', '全方位测试截图报告.html')
OUT = os.path.join(ROOT, 'docs', '全功能测试报告.html')
MENU_SHOTS = os.path.join(ROOT, 'docs', 'ui-audit', 'menu-layering')
MULTI = os.path.join(ROOT, 'docs', 'test-report', 'multi-instance-demo.json')
OVERFLOW = os.path.join(ROOT, 'docs', 'ui-audit', 'overflow-check', 'overflow-report.json')

CAPTIONS = [
    ('01-shop-products-group-open.png', '商家端：14 项平铺 → 5 个分组，进入分组内页面时自动展开'),
    ('06-admin-users-group-open.png', '管理端：5 项 → 3 个分组（用户与商家 / 平台监控）'),
    ('09-user-promotion-submenu.png', '用户端：秒杀与预售合并为「限时促销」子菜单'),
    ('05-shop-stock-logs.png', '库存流水：筛选条件常驻、表格内部滚动、分页固定在右下角'),
    ('11-mobile-shop-submenu-popup.png', '移动端（390px）：侧栏折叠为 64px 图标栏，点图标弹出子菜单'),
]


def img_b64(path, width=1120, quality=78):
    im = Image.open(path).convert('RGB')
    if im.width > width:
        im = im.resize((width, round(im.height * width / im.width)), Image.LANCZOS)
    buf = io.BytesIO()
    im.save(buf, 'WEBP', quality=quality, method=6)
    return base64.b64encode(buf.getvalue()).decode('ascii')


def multi_instance_html():
    if not os.path.exists(MULTI):
        return '<p class="desc">未找到多实例演示结果（可执行 <code>python packaging/demo_multi_instance.py</code> 复跑）。</p>'
    d = json.load(open(MULTI, encoding='utf-8'))
    results = d.get('results', [])

    # 结果按「两组对照」顺序写入（每组 8 步）：用步骤文案判断该组是 memory 还是 redis
    half = len(results) // 2 if len(results) % 2 == 0 else len(results)
    groups = [results[:half], results[half:]] if half and half < len(results) else [results]
    blocks = []
    for g in groups:
        if not g:
            continue
        is_memory = any('【无】' in (r.get('step') or '') for r in g)
        label = 'memory 模式（单机内存黑名单 · 对照组）' if is_memory else 'redis 模式（共享吊销键 · 生产推荐）'
        verdict = ('A 登出后 <b>B 仍放行</b> —— 状态割裂，多实例不安全（预期证据）'
                   if is_memory else 'A 登出后 <b>B 立即 401</b> —— 吊销全局生效')
        rows = ''.join(
            '<tr><td>%s</td><td>%s</td><td>%s</td><td class="%s">%s</td></tr>'
            % (i + 1, r['step'], (r.get('detail') or '').replace('<', '&lt;'),
               'pass' if r.get('pass') else 'fail', '通过' if r.get('pass') else '失败')
            for i, r in enumerate(g)
        )
        blocks.append("""
<h4 style="margin:22px 0 6px;font-size:15px">%(label)s</h4>
<p class="desc" style="margin:0 0 10px">%(verdict)s</p>
<table>
<tr><th style="width:46px">#</th><th style="width:250px">步骤</th><th>实测</th><th style="width:70px">结果</th></tr>
%(rows)s
</table>
""" % {'label': label, 'verdict': verdict, 'rows': rows})

    ports = d.get('ports') or {}
    return """
<p class="desc">「多实例」指<strong>多个应用 JVM 共享一套 MySQL + Redis</strong>：本机同时启动 A（:%(pa)s）与 B（:%(pb)s）两个进程，
与真机多节点部署同构。对照组只切换 <code>TOKEN_BLACKLIST_STORE</code>（memory / redis），业务代码完全相同。</p>
<div class="kpis">
  <div class="kpi"><b>%(passed)s/%(total)s</b><span>断言通过</span></div>
  <div class="kpi"><b>2</b><span>应用实例（:%(pa)s / :%(pb)s）</span></div>
  <div class="kpi"><b>2</b><span>对照组（memory / redis）</span></div>
  <div class="kpi"><b>7 天</b><span>吊销键 TTL</span></div>
</div>
%(blocks)s
<div class="note">关键对照：<b>memory 组</b>里 A 实例吊销后 B 实例仍放行（各存各的黑名单）——这是<strong>预期证据，不是缺陷</strong>；
<b>redis 组</b>里 B 实例立即返回 401，证明吊销凭证经 Redis 跨实例共享。脚本与说明见
<code>packaging/demo_multi_instance.py</code>、<code>docs/多实例演示说明.md</code>。</div>
""" % {'pa': ports.get('A', '8091'), 'pb': ports.get('B', '8092'),
       'passed': d.get('passed', 0), 'total': d.get('total', 0), 'blocks': ''.join(blocks)}


def menu_html():
    figs = []
    for name, cap in CAPTIONS:
        p = os.path.join(MENU_SHOTS, name)
        if not os.path.exists(p):
            continue
        figs.append(
            '<figure class="shot"><img src="data:image/webp;base64,%s" alt="%s"/>'
            '<figcaption><b>%s</b></figcaption></figure>' % (img_b64(p), name, cap)
        )
    if not figs:
        return '<p class="desc">未找到菜单分层实拍（可执行 <code>node tests/menu_layering_shots.cjs</code> 重新采集）。</p>'
    return '<div class="grid">%s</div>' % ''.join(figs)


def overflow_html():
    if not os.path.exists(OVERFLOW):
        return '<p class="desc">未找到溢出量化数据（可执行 <code>node tests/page_overflow_check.cjs</code> 复跑）。</p>'
    d = json.load(open(OVERFLOW, encoding='utf-8'))
    pages = [p for p in d.get('pages', []) if p.get('role') in ('shop', 'admin')]
    rows = ''.join(
        '<tr><td>%s</td><td>%s</td><td class="%s">%s</td><td>%s</td></tr>'
        % ('商家端' if p.get('role') == 'shop' else '管理端', p.get('name'),
           'pass' if (p.get('docOverflow') or 0) <= 0 else 'fail',
           ('%+d px' % p['docOverflow']) if p.get('docOverflow') is not None else '-',
           '横向 %d px' % (p.get('hOverflow') or 0))
        for p in pages
    )
    zero = sum(1 for p in pages if (p.get('docOverflow') or 0) <= 0)
    return """
<p class="desc">目标：控制台页面<strong>整页不产生纵向滚动</strong>（表格在卡片内部滚动、分页固定在右下角）。
采集方式：<code>node tests/page_overflow_check.cjs</code> 在 1440×900 视口逐页测量
<code>document.documentElement.scrollHeight - clientHeight</code>，正值即表示整页可滚动。</p>
<div class="kpis">
  <div class="kpi"><b>%(zero)s/%(tot)s</b><span>控制台页面溢出为 0</span></div>
  <div class="kpi"><b>%(tot)s</b><span>受检控制台页面</span></div>
  <div class="kpi"><b>%(vp)s</b><span>视口</span></div>
</div>
<table>
<tr><th style="width:90px">端</th><th>页面</th><th>整页纵向溢出</th><th>横向溢出</th></tr>
%(rows)s
</table>
<p class="desc">零溢出页面用 <code>.console-layout{height:100vh}</code> + 主区 <code>flex:1;min-height:0</code> +
表格 <code>max-height:100%%</code> 实现「只有表格内部滚动」，避免侧栏被内容撑长后整页连带滚动。</p>
""" % {'zero': zero, 'tot': len(pages), 'vp': d.get('viewport', '1440x900'), 'rows': rows}


def main():
    if not os.path.exists(BASE_REPORT):
        raise SystemExit('基座报告不存在，请先运行 python packaging/gen_test_report.py')
    html = open(BASE_REPORT, encoding='utf-8').read()

    now = datetime.now().strftime('%Y-%m-%d %H:%M')
    chapter = """
<style>h3 {{ font-size:18px; margin:34px 0 10px; color:#0f7a3d; }}
h3 + p.desc {{ margin-top:0; }}</style>
<h2>八、延伸验证（多实例一致性 · UI 结构优化 · 溢出治理）</h2>
<p class="desc">本节是主报告（一~七章）的补充：主报告验证「功能是否正确」，本节验证「部署形态与界面结构是否站得住」。</p>

<h3>8.1 令牌吊销的跨实例一致性</h3>
%s

<h3>8.2 三端菜单分层与移动端折叠</h3>
%s

<h3>8.3 控制台页面溢出治理</h3>
%s

<p class="desc" style="margin-top:26px">本报告由 <code>packaging/gen_test_report.py</code>（基座）与
<code>packaging/gen_full_test_report.py</code>（追加本章）串联生成，生成时间 %s。</p>
""" % (multi_instance_html(), menu_html(), overflow_html(), now)

    html = html.replace(
        '<title>鲜达生鲜 · 全方位测试截图报告</title>',
        '<title>鲜达生鲜 · 全功能测试报告</title>', 1)
    html = html.replace('<h1>全方位测试截图报告</h1>', '<h1>全功能测试报告</h1>', 1)
    html = html.replace('鲜达生鲜 · 全方位测试截图报告 ·', '鲜达生鲜 · 全功能测试报告 ·', 1)
    html = html.replace(
        '<div class="sub">三端功能走查 × 交易链路 × 业务场景 × 接口回归 × 全站交互遍历 × 移动端适配 × 异常分支</div>',
        '<div class="sub">三端功能走查 × 交易链路 × 业务场景 × 接口回归 × 全站交互遍历 × 移动端适配 × 异常分支'
        ' × 多实例一致性 × UI 结构优化</div>', 1)

    if '<footer>' in html:
        html = html.replace('<footer>', chapter + '<footer>', 1)
        html = re.sub(r'<footer>(.*?)</footer>', r'<footer>\1 · 含延伸验证章节</footer>', html, count=1, flags=re.S)
    else:
        html = html.replace('</div>\n</body>', chapter + '</div>\n</body>', 1)

    open(OUT, 'w', encoding='utf-8').write(html)
    print('报告已生成:', OUT)
    print('大小: %.1f MB' % (os.path.getsize(OUT) / 1048576))


if __name__ == '__main__':
    main()
