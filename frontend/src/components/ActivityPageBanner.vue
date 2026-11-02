<template>
  <!-- 活动页统一横幅：四个活动页（秒杀/预售/节气专场/惜食盲盒）共用同一几何
       （padding/min-height/圆角/标题字号/间距一致），配色按会场主题区分。 -->
  <div class="act-banner" :class="theme">
    <div class="ab-main">
      <div v-if="$slots.kicker" class="ab-kicker"><slot name="kicker" /></div>
      <h1 class="ab-title">{{ title }}</h1>
      <p class="ab-sub">{{ subtitle }}</p>
    </div>
    <div v-if="$slots.aside" class="ab-aside"><slot name="aside" /></div>
  </div>
</template>

<script setup>
defineProps({
  title: { type: String, required: true },
  subtitle: { type: String, default: '' },
  /** 主题类：'seckill' | 'presale' | 'solar term-shuangjiang'（24 节气各一段）| 'solar season-AUTUMN'（四季兜底）| 'blindbox' */
  theme: { type: String, default: 'seckill' }
})
</script>

<style scoped>
.act-banner {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  color: var(--text-invert);
  border-radius: var(--radius-lg);
  padding: 30px 32px;
  min-height: 144px;
  margin-bottom: 18px;
  box-sizing: border-box;
  transition: background 0.3s;
  box-shadow: 0 14px 30px rgba(120, 40, 20, 0.16);
}

/* 装饰：光斑，避免大面积纯色发空（与原 promo-banner 同写法） */
.act-banner::after {
  content: "";
  position: absolute;
  right: -50px;
  top: -70px;
  width: 260px;
  height: 260px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(255, 255, 255, 0.22), transparent 68%);
  pointer-events: none;
}

.ab-main {
  position: relative;
  z-index: 1;
  min-width: 0;
}

.ab-kicker {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
  font-size: var(--fs-xs);
  opacity: 0.92;
}

.ab-kicker :deep(.el-tag) {
  background: rgba(255, 255, 255, 0.18);
  border-color: rgba(255, 255, 255, 0.4);
  color: var(--text-invert);
}

.ab-title {
  margin: 0 0 6px;
  font-size: var(--fs-3xl);
  font-weight: 700;
  letter-spacing: 1px;
  line-height: 1.2;
}

.ab-sub {
  margin: 0;
  font-size: var(--fs-sm);
  opacity: 0.9;
}

.ab-aside {
  position: relative;
  z-index: 1;
  text-align: right;
  font-size: var(--fs-xs);
  opacity: 0.92;
}

.ab-aside .ab-count-label {
  font-size: var(--fs-xs);
  opacity: 0.9;
}

.ab-aside .ab-count {
  font-size: var(--fs-2xl);
  font-weight: 700;
  margin: 2px 0;
  line-height: 1.25;
}

.ab-aside .ab-count i {
  font-style: normal;
  display: inline-block;
  min-width: 1.6em;
  padding: 1px 5px;
  border-radius: var(--radius-sm);
  background: rgba(0, 0, 0, 0.22);
  text-align: center;
}

.ab-aside .ab-count em {
  font-style: normal;
  margin: 0 2px;
}

/* ===== 会场主题色（只用品牌色板令牌） ===== */
.act-banner.seckill {
  background: linear-gradient(135deg, var(--brand-price) 0%, var(--brand-price-deep) 60%, var(--red-800) 100%);
}

.act-banner.presale {
  background: linear-gradient(135deg, var(--brand-accent) 0%, var(--brand-accent-deep) 60%, var(--brand-accent-text) 100%);
}

/* 节气专场：四季节令各一段品牌内已有色值渐变 */
.act-banner.solar {
  background: linear-gradient(135deg, var(--green-mid) 0%, var(--brand-green-deep) 60%, var(--brand-green-dark) 100%);
}

.act-banner.season-SUMMER {
  background: linear-gradient(135deg, var(--teal-600) 0%, var(--brand-green-deep) 60%, var(--brand-green-dark) 100%);
}

.act-banner.season-AUTUMN {
  background: linear-gradient(135deg, var(--brand-accent) 0%, var(--brand-accent-deep) 60%, var(--brand-accent-text) 100%);
}

/* 霜降特配：秋令收官「枫红入冬」，橙起步、深红收尾，与预售橙（b45309 收尾）区分 */
.act-banner.season-FROST,
.act-banner.term-shuangjiang {
  background: var(--grad-shuangjiang);
}

/* ===== 24 节气专属渐变（--grad-* 令牌见 index.css；色相随季节流转，
        未命中时仍由上方四季 season-* 类兜底） ===== */
.act-banner.term-lichun { background: var(--grad-lichun); }
.act-banner.term-yushui { background: var(--grad-yushui); }
.act-banner.term-jingzhe { background: var(--grad-jingzhe); }
.act-banner.term-chunfen { background: var(--grad-chunfen); }
.act-banner.term-qingming { background: var(--grad-qingming); }
.act-banner.term-guyu { background: var(--grad-guyu); }
.act-banner.term-lixia { background: var(--grad-lixia); }
.act-banner.term-xiaoman { background: var(--grad-xiaoman); }
.act-banner.term-mangzhong { background: var(--grad-mangzhong); }
.act-banner.term-xiazhi { background: var(--grad-xiazhi); }
.act-banner.term-xiaoshu { background: var(--grad-xiaoshu); }
.act-banner.term-dashu { background: var(--grad-dashu); }
.act-banner.term-liqiu { background: var(--grad-liqiu); }
.act-banner.term-chushu { background: var(--grad-chushu); }
.act-banner.term-bailu { background: var(--grad-bailu); }
.act-banner.term-qiufen { background: var(--grad-qiufen); }
.act-banner.term-hanlu { background: var(--grad-hanlu); }
.act-banner.term-lidong { background: var(--grad-lidong); }
.act-banner.term-xiaoxue { background: var(--grad-xiaoxue); }
.act-banner.term-daxue { background: var(--grad-daxue); }
.act-banner.term-dongzhi { background: var(--grad-dongzhi); }
.act-banner.term-xiaohan { background: var(--grad-xiaohan); }
.act-banner.term-dahan { background: var(--grad-dahan); }

.act-banner.season-WINTER {
  background: linear-gradient(135deg, var(--brand-green-identity) 0%, var(--brand-green-deep) 60%, var(--brand-green-dark) 100%);
}

/* 惜食盲盒：深绿→中绿（与节气的 mid→deep→dark 方向相反，视觉可区分） */
.act-banner.blindbox {
  background: linear-gradient(120deg, var(--brand-green-deep) 0%, var(--green-mid) 100%);
}
</style>
