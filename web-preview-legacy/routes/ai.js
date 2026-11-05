'use strict';
/**
 * 站内 AI 问答（规则引擎）：与 Java AiAssistantService 逐字对齐。
 * 参数设计对标盒马 AIAsk：question + entry + productId/orderNo 上下文 + sessionId/questionId。
 */
const crypto = require('crypto');
const db = require('../lib/store');
const U = require('../lib/util');
const SA = require('../lib/storage-advice');
const RC = require('../lib/recipes');
const D = require('../lib/domain');
const LLM = require('../lib/llm');
const { biz } = require('../lib/core');

const LLM_SYSTEM_PROMPT =
  '你是生鲜电商「鲜达生鲜」的客服导购助手。只回答与生鲜购买、保鲜储存、配送、售后、优惠、菜谱相关的问题；' +
  '使用简体中文，回答不超过 120 字，语气友好、直接可执行。' +
  '以「平台标准口径」为事实依据，不要编造订单状态、物流位置或未提供的优惠。' +
  '用户在问某种食材怎么保存、怎么吃、多久能到等生鲜问题时，必须直接给出具体建议，' +
  '禁止以“只能协助生鲜购物”等理由拒答；即使问题中的食材与当前商品不同，也按用户所问回答。' +
  '与生鲜购物完全无关的问题，再礼貌说明你只能协助生鲜相关事项。';

function isRefusal(answer) {
  return ['只能协助生鲜', '咨询专门的', '无法回答', '抱歉，您问的是'].some((k) => answer.includes(k));
}

const ANSWER_REFUND = '生鲜订单签收前可直接取消，取消即全额退回；已签收或已完成订单可在收货后 7 天内申请售后退款。商家审核不通过时可申请平台介入，平台核实后直接退款。';
const ANSWER_DELIVERY = '本平台支持半小时达与次日达两种配送；配送范围按收货地址所在城市匹配配送区域，满额免运费（以结算页为准）；冷链商品全程温控，一旦超温会暂缓发货并站内信通知。';
const ANSWER_PROMO = '可在「优惠活动」页查看满减、临期折扣与优惠券；结算时系统自动匹配最优优惠组合。';
const ANSWER_STORAGE_GENERIC = '生鲜到手后：叶菜 2 天内吃完、莓类 2~3 天、冰鲜 24 小时内、冷冻 -18℃ 可长期保存；订单详情页已按保质期为你排好「先吃顺序」。';
const ANSWER_FALLBACK = '我可以帮你查：保质期与保鲜建议、配送与运费、售后与退款、优惠活动。带上商品或订单号问我更准。';

function normalize(question) {
  if (question == null) return '';
  const s = String(question).replace(/[\u0000-\u001f\u007f-\u009f]/g, ' ').trim();
  return s.length > 200 ? s.slice(0, 200) : s;
}

function containsAny(s, keys) {
  return keys.some((k) => s.includes(k));
}

function detectIntent(q, productId) {
  if (containsAny(q, ['退款', '退货', '售后', '赔付', '赔偿', '退钱', '能退吗', '取消订单'])) return 'REFUND';
  if (containsAny(q, ['保存', '保鲜', '存放', '保质', '变质', '过期', '冷冻', '冷藏', '多久能吃', '先吃', '放几天', '能放', '贮存', '冰箱'])) return 'STORAGE';
  if (containsAny(q, ['配送', '多久', '什么时候', '多长时间', '几时到', '几点到', '运费', '起送', '送达', '冷链'])) return 'DELIVERY';
  if (containsAny(q, ['优惠', '券', '折扣', '满减', '活动'])) return 'PROMO';
  if (containsAny(q, ['菜谱', '吃什么', '怎么做', '做菜', '做饭', '晚餐', '晚饭', '早餐', '午餐', '今晚'])) return 'RECIPE';
  return productId == null ? 'FALLBACK' : 'PRODUCT';
}

function levelOf(p) {
  return p && p.freshnessLevel ? p.freshnessLevel : 'FRESH';
}

function levelText(level) {
  if (level === 'FROZEN') return '-18℃ 冷冻';
  if (level === 'COLD') return '0~4℃ 冷藏';
  return '常温/冷藏均可';
}

function shelfLife(p) {
  return p && p.shelfLifeDays > 0 ? p.shelfLifeDays : 7;
}

function categoryName(p) {
  if (!p || p.categoryId == null) return null;
  const c = db.state.categories.find((x) => x.id === p.categoryId);
  return c ? c.name : null;
}


/** 菜谱意图回答（与 Java AiAssistantService.answerFromRecipes 逐字对齐） */
function answerFromRecipes(userId, orderNo, productId, q) {
  let rec;
  try {
    rec = RC.recommend({ id: userId }, orderNo, productId, 3);
  } catch (e) {
    rec = null;
  }
  if (!rec || !rec.recipes.length) {
    return '暂时没有找到合适的菜谱，你可以告诉我想吃什么（例如「番茄炒蛋怎么做」），或先去逛逛食材。';
  }
  for (const r of rec.recipes) {
    if (q.includes(r.name)) {
      return `「${r.name}」做法：${r.steps.map((s, i) => `${i + 1}) ${s}`).join('；')}。约 ${r.timeMinutes} 分钟，难度${r.difficulty}。`;
    }
  }
  const top = rec.recipes.slice(0, 2);
  let sb = top.length === 2 ? '推荐两道菜：' : '推荐一道菜：';
  top.forEach((r, i) => {
    sb += `${i === 0 ? '①' : '②'}${r.name}（${r.timeMinutes} 分钟，${r.difficulty}`;
    if (r.matched && r.matched.length) sb += `，用到了「${r.matched.join('」「')}」`;
    sb += '）' + (i < top.length - 1 ? '；' : '。');
  });
  sb += '想吃哪道，我把分步做法发给你；缺的食材也能直接一键加购。';
  return sb;
}

/** 订单上下文（保留原有函数） */
/** 订单上下文：订单不存在/不属于本人时走商品或通用建议（不泄露订单是否存在） */
function answerFromOrder(userId, orderNo) {
  if (!orderNo || !String(orderNo).trim()) return null;
  const o = db.state.orders.find((x) => x.orderNo === String(orderNo).trim() && x.userId === userId);
  if (!o) return null;
  try {
    const advice = SA.adviceForOrder(o);
    const items = advice.items;
    let sb = `你的订单共 ${items.length} 件商品：建议先吃「${items[0].productName}」（保质期 ${items[0].shelfLifeDays} 天）`;
    if (items.length > 1) sb += `，其次「${items[1].productName}」`;
    if (items.length > 2) sb += '……';
    sb += '；完整食用顺序见订单详情页「保鲜与食用建议」。';
    return sb;
  } catch (e) {
    return null;
  }
}

/** 组装不含隐私的业务上下文交给大模型；未配置/失败/限流返回 null，保留规则回答 */
async function askLlm(u, q, intent, productId, orderNo, ruleAnswer) {
  if (!LLM.enabled()) return null;
  let prompt = `平台标准口径：${ruleAnswer}\n意图：${intent}\n`;
  if (productId != null) {
    const p = db.state.products.find((x) => x.id === productId);
    if (p) {
      prompt += `商品：${p.name}，现价 ¥${Number(p.price).toFixed(2)}，产地 ${p.originPlace}，` +
        `保质期 ${shelfLife(p)} 天，${levelText(levelOf(p))}\n`;
    }
  }
  if (orderNo && String(orderNo).trim()) {
    const o = db.state.orders.find((x) => x.orderNo === String(orderNo).trim() && x.userId === u.id);
    if (o) {
      const names = db.state.orderItems.filter((i) => i.orderId === o.id).slice(0, 3)
        .map((i) => i.productName).filter(Boolean);
      prompt += `订单：${o.orderNo}，当前状态：${D.STATUS_TEXT[o.status] || o.status}` +
        (names.length ? `，商品：${names.join('、')}` : '') + '\n';
    }
  }
  prompt += `用户问题：${q}`;
  return LLM.answer(u.id, LLM_SYSTEM_PROMPT, prompt);
}

module.exports = function register(app) {
  app.post('/api/ai/ask', async (ctx) => {
    const u = ctx.requireUser();
    const b = ctx.body || {};
    if (typeof b.question === 'string' && b.question.length > 200) throw biz('问题最多 200 字');
    if (typeof b.entry === 'string' && b.entry.length > 32) throw biz('entry 过长');
    if (typeof b.orderNo === 'string' && b.orderNo.length > 64) throw biz('orderNo 过长');
    if (typeof b.sessionId === 'string' && b.sessionId.length > 64) throw biz('sessionId 过长');
    if (typeof b.questionId === 'string' && b.questionId.length > 64) throw biz('questionId 过长');
    const q = normalize(b.question);
    if (!q) throw biz('请先输入你的问题');

    const productId = b.productId == null || b.productId === '' ? null : parseInt(b.productId, 10);
    const intent = detectIntent(q, productId);
    let answer;
    const suggestions = [];

    if (intent === 'REFUND') {
      answer = ANSWER_REFUND;
      suggestions.push('我的订单可以取消吗？', '售后多久到账？');
    } else if (intent === 'STORAGE') {
      const viaOrder = answerFromOrder(u.id, b.orderNo);
      if (viaOrder) {
        answer = viaOrder;
      } else if (productId != null) {
        const p = db.state.products.find((x) => x.id === productId);
        answer = p == null ? ANSWER_STORAGE_GENERIC
          : `「${p.name}」保质期 ${shelfLife(p)} 天；${SA.tipFor(levelOf(p), categoryName(p))}`;
      } else {
        answer = ANSWER_STORAGE_GENERIC;
      }
      suggestions.push('订单里的东西先吃哪个？', '冷冻的怎么解冻？');
    } else if (intent === 'DELIVERY') {
      answer = ANSWER_DELIVERY;
      suggestions.push('现在下单多久能到？', '冷链商品会超温吗？');
    } else if (intent === 'PROMO') {
      answer = ANSWER_PROMO;
      suggestions.push('今天有什么优惠？', '临期折扣怎么算？');
    } else if (intent === 'RECIPE') {
      answer = answerFromRecipes(u.id, b.orderNo, productId, q);
      suggestions.push('番茄炒蛋怎么做？', '还缺什么食材？');
    } else if (intent === 'PRODUCT') {
      const p = db.state.products.find((x) => x.id === productId);
      if (!p) {
        answer = ANSWER_FALLBACK;
      } else {
        answer = `「${p.name}」现价 ¥${Number(p.price).toFixed(2)}，产地 ${p.originPlace}，保质期 ${shelfLife(p)} 天，${levelText(levelOf(p))}；${SA.tipFor(levelOf(p), categoryName(p))}`;
      }
      suggestions.push('这个怎么保存？', '有优惠吗？');
    } else {
      answer = ANSWER_FALLBACK;
      suggestions.push('叶菜能放几天？', '多久能送到？', '怎么申请退款？');
    }

    // 真实大模型作答（以规则回答为依据）；失败/超时/超频保留规则回答
    let source = 'rule';
    const llmAnswer = await askLlm(u, q, intent, productId, b.orderNo, answer);
    if (llmAnswer && !isRefusal(llmAnswer)) {
      answer = llmAnswer;
      source = 'llm';
    }

    const sessionId = b.sessionId && String(b.sessionId).trim()
      ? String(b.sessionId).trim() : crypto.randomUUID();
    const questionId = b.questionId && String(b.questionId).trim()
      ? String(b.questionId).trim() : `q-${Date.now()}`;
    ctx.ok({
      sessionId,
      questionId,
      intent,
      answer,
      suggestions,
      context: {
        entry: b.entry && String(b.entry).trim() ? String(b.entry).trim() : 'unknown',
        productId,
        orderNo: b.orderNo && String(b.orderNo).trim() ? String(b.orderNo).trim() : null
      },
      source,
      answeredAt: U.fmt(Date.now())
    });
  });
};
