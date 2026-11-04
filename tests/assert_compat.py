#!/usr/bin/env python3
"""回归脚本共用的「请求被拒绝」判定口径（零依赖，仅标准库）。

背景
----
后端返回码有一套明确分层（见 GlobalExceptionHandler / JwtInterceptor / WebMvcConfig）：

    code=200  成功
    code=400  入参非法（JSON 解析/类型不匹配）
    code=401  未登录或令牌失效
    code=403  已登录但角色不足（ForbiddenException）
    code=500  业务异常（BizException，消息可读）

历史上大量回归断言把「被拒绝」写死成 ``code == 500`` 或 ``code in (401, 500)``。
2026-11-04 角色鉴权从 BizException 升级为 ForbiddenException 后，三处越权断言
立刻假红；同一时期未登录、参数校验的返回码也在细化，硬编码清单只会越拖越长。

约定
----
**断言「被拒绝」时用 ``denied(body, http_status)``，不要再枚举具体码。**
需要校验原因时叠加 ``denied_with(..., 关键词)`` 或额外断言 message/data。
需要精确校验某一类语义（例如「必须是 403 权限不足」）时才直接判 code，
并在断言名里写清楚，避免把「系统异常」误当成「权限拦截」而放过真缺陷。

注意：本后端为了兼容老前端，绝大多数错误是 **HTTP 200 + body.code != 200**，
因此只看 HTTP status 会漏判；而网关/框架先行拒绝时又可能只有 4xx 没有 JSON body，
所以两者都要看。连接失败时 req() 返回 ``{"raw": ...}``（无 code），
denied() 会返回 False，不会被误判成「成功拦截」。
"""
from typing import Any, Dict, Optional

#: 唯一表示成功的业务码；其余 int 码一律视为拒绝
SUCCESS_CODE = 200


def denied(body: Optional[Dict[str, Any]], http_status: Optional[int] = None) -> bool:
    """请求是否被拒绝（业务码或 HTTP 层任一表达拒绝即为 True）。"""
    if isinstance(body, dict):
        code = body.get("code")
        if isinstance(code, int) and code != SUCCESS_CODE:
            return True
    if isinstance(http_status, int) and http_status >= 400:
        return True
    return False


def denied_with(body: Optional[Dict[str, Any]], http_status: Optional[int],
                *keywords: str) -> bool:
    """被拒绝且错误消息命中任一关键词（用于区分「拦对了」和「报错了」）。"""
    if not denied(body, http_status):
        return False
    message = (body or {}).get("message") if isinstance(body, dict) else None
    message = message or ""
    return not keywords or any(k in message for k in keywords)


def no_leak(body: Optional[Dict[str, Any]]) -> bool:
    """拒绝响应未夹带业务数据（越权断言应叠加此条，防止「拦住了但把数据吐出来了」）。"""
    return isinstance(body, dict) and not body.get("data")
