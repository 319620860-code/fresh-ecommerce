'use strict';
/**
 * 真实大模型问答（智谱 GLM / OpenAI 兼容 chat/completions）。
 * 未配置 Key、超时、限流或异常一律返回 null，由 routes/ai.js 回退规则回答。
 */
const ENABLED = (process.env.AI_ENABLED || '1') !== '0';
const KEY = process.env.AI_API_KEY || process.env.ZHIPU_API_KEY || '';
const BASE = (process.env.AI_API_BASE || 'https://open.bigmodel.cn/api/paas/v4').replace(/\/+$/, '');
const MODEL = process.env.AI_MODEL || 'glm-4-flash';
const TIMEOUT_MS = Number(process.env.AI_TIMEOUT_MS) || 8000;
const USER_LIMIT = 20;
const USER_WINDOW_MS = 60 * 1000;
const userCalls = new Map();

function enabled() {
  return ENABLED && !!KEY;
}

function allow(userId) {
  const now = Date.now();
  const arr = userCalls.get(userId) || [];
  const fresh = arr.filter((t) => t >= now - USER_WINDOW_MS);
  if (fresh.length >= USER_LIMIT) {
    userCalls.set(userId, fresh);
    return false;
  }
  fresh.push(now);
  userCalls.set(userId, fresh);
  return true;
}

async function answer(userId, systemPrompt, userPrompt) {
  if (!enabled() || userId == null) return null;
  if (!allow(userId)) return null;
  try {
    const resp = await fetch(`${BASE}/chat/completions`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: 'Bearer ' + KEY
      },
      body: JSON.stringify({
        model: MODEL,
        temperature: 0.2,
        max_tokens: 400,
        messages: [
          { role: 'system', content: systemPrompt },
          { role: 'user', content: userPrompt }
        ]
      }),
      signal: AbortSignal.timeout(TIMEOUT_MS)
    });
    if (!resp.ok) {
      console.warn('[llm] HTTP', resp.status);
      return null;
    }
    const data = await resp.json();
    const msg = data && data.choices && data.choices[0] && data.choices[0].message;
    const content = msg && typeof msg.content === 'string' ? msg.content.trim() : '';
    if (!content) return null;
    return content.length > 500 ? content.slice(0, 500) : content;
  } catch (e) {
    console.warn('[llm] answer failed:', e.message);
    return null;
  }
}

module.exports = { enabled, answer };
