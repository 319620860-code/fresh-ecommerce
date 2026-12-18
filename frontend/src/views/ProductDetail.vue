<template>
  <div class="detail-page page-container" v-loading="loading">
    <template v-if="product">
      <!-- 面包屑 -->
      <el-breadcrumb separator="/" class="breadcrumb">
        <el-breadcrumb-item :to="{ path: '/' }">首页</el-breadcrumb-item>
        <el-breadcrumb-item :to="{ path: '/products', query: { categoryId: product.categoryId } }">
          {{ product.categoryName || '全部分类' }}
        </el-breadcrumb-item>
        <el-breadcrumb-item>{{ product.name }}</el-breadcrumb-item>
      </el-breadcrumb>

      <!-- 可见性提示：下架商品 / 未过审店铺 → 保留只读展示但关闭购买入口 -->
      <el-alert
        v-if="!product.purchasable"
        class="unavailable-alert"
        type="warning"
        show-icon
        :closable="false"
        :title="product.unavailableReason || '该商品暂不可购买'"
        description="页面信息仅供查看，购买入口已关闭；历史订单仍可在订单列表中查看。"
      />
      <!-- 规格失效：URL 带 ?specId= 指向已下架规格，明确提示而不是按基础价结算 -->
      <el-alert
        v-if="specInvalid"
        class="spec-invalid-alert"
        type="warning"
        show-icon
        :closable="false"
        :title="specInvalid"
        description="已为你展示在售规格，请重新选择后再下单。"
      />

      <div class="detail-layout">
        <!-- 左：图片区 -->
        <div class="gallery custom-card">
          <div class="main-image" :class="imageClass(product)">
            <LazyImg :src="product.mainImage" class="prod-img" alt="" />
            <el-tag v-if="product.discountPrice" type="danger" size="small" class="discount-tag" round>
              临期 {{ formatRate(product.discountRate) }}折
            </el-tag>
          </div>
          <div class="thumbs">
            <div v-for="(img, i) in product.images" :key="i" class="thumb" :class="imageClass(product)">
              <LazyImg :src="img" class="prod-img" alt="" />
            </div>
          </div>
        </div>

        <!-- 右：信息区 -->
        <div class="info custom-card">
          <h1 class="title">{{ product.name }}</h1>
          <p class="subtitle">{{ product.subtitle }}</p>

          <div class="price-panel">
            <div class="price-row">
              <span class="price-label">到手价</span>
              <span class="price-symbol">¥</span>
              <span class="price">{{ formatPrice(displayPrice) }}</span>
              <del v-if="displayOriginalPrice" class="original-price"
                >¥{{ formatPrice(displayOriginalPrice) }}</del
              >
              <el-tag v-if="product.discountPrice && !specs.length" type="danger" size="small" effect="dark" round
                >临期特惠</el-tag
              >
            </div>
            <div class="price-meta">
              <span v-if="product.discountPrice && !specs.length"
                >原价 ¥{{ formatPrice(product.originalPrice) }} · 折扣
                {{ formatRate(product.discountRate) }} 折</span
              >
              <span v-else-if="specs.length && !selectedSpec">请选择在售规格以查看价格</span>
              <span v-else-if="specs.length">规格价已选定 · 库存共享</span>
              <span v-else>产地直发 · 现货速发</span>
            </div>
            <!-- 会员价透明：折扣率来自会员中心，结算时会按同一口径自动抵扣 -->
            <div v-if="memberRate < 1 && displayPrice != null" class="member-price-hint">
              <el-icon><Medal /></el-icon>
              <span
                >{{ memberLevelName }}会员价 ¥{{ formatPrice(memberPrice) }}（{{ memberRateLabel }} 折，结算自动抵扣）</span
              >
            </div>
          </div>

          <!-- 配送时效：按商品所属门店 + 默认收货地址调用配送资格接口，与结算页同一口径 -->
          <div v-if="deliveryEta.state !== 'idle'" class="eta-strip" :class="'eta-' + deliveryEta.state">
            <el-icon class="eta-icon"><Van /></el-icon>
            <div class="eta-body">
              <span class="eta-title">{{ deliveryEta.title }}</span>
              <span class="eta-sub">{{ deliveryEta.sub }}</span>
            </div>
          </div>

          <!-- 半小时达履约细则：只渲染已填真值的条目，占位项整条不出现（含标签），见 config/siteInfo.js -->
          <ul v-if="deliveryPolicyItems.length" class="delivery-policy">
            <li v-for="item in deliveryPolicyItems" :key="item.label">
              <span class="dp-k">{{ item.label }}</span>{{ item.text }}
            </li>
          </ul>

          <div class="meta-grid">
            <div class="meta-item">
              <span class="meta-label">新鲜度</span>
              <el-tooltip :content="freshnessDesc(product.freshnessLevel)" placement="top">
                <el-tag :type="freshnessTagType(product.freshnessLevel)" size="small" round class="fresh-tag">{{
                  freshnessText(product.freshnessLevel)
                }}</el-tag>
              </el-tooltip>
              <span class="fresh-explain">{{ freshnessExplain(product.freshnessLevel) }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">配送</span>
              <el-tag v-if="product.coldChainRequired === 1" type="primary" size="small" effect="plain" round
                >冷链配送</el-tag
              >
              <span v-else class="meta-value">普通配送</span>
              <!-- D4 承诺分层：冷链/冻品单独承诺，超时自动兑付无需申请（免运费单改赔券） -->
              <el-tooltip
                content="承诺时效内送达；超时系统自动退还配送费，满额免运费的单改赔无门槛补偿券，均无需申请"
                placement="top"
              >
                <el-tag type="warning" size="small" effect="plain" round style="margin-left: 6px"
                  >超时必赔</el-tag
                >
              </el-tooltip>
            </div>
            <div class="meta-item">
              <span class="meta-label">产地</span
              ><span class="meta-value">{{ product.originPlace || '--' }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">规格</span><span class="meta-value">1 {{ product.unit }}</span>
            </div>
            <!-- D6 份量标签：一人食 / 家庭装，辅助快速决策 -->
            <div v-if="product.servingTag" class="meta-item">
              <span class="meta-label">份量</span>
              <el-tag :type="product.servingTag === 'SMALL' ? 'success' : 'info'" size="small" effect="plain" round>
                {{ product.servingTag === 'SMALL' ? '一人份小包装' : '家庭装' }}
              </el-tag>
            </div>
            <!-- D2 规格透明：按重量售卖的生鲜公示标重与允许偏差，缺重自动补差的比对依据 -->
            <div v-if="displaySpecWeight" class="meta-item">
              <span class="meta-label">标重</span>
              <span class="meta-value"
                >{{ displaySpecWeight }}g<template v-if="product.weightTolerance"
                  >（允许偏差 ±{{ (product.weightTolerance * 100).toFixed(0) }}%，缺重自动补差）</template
                ></span
              >
            </div>
            <div class="meta-item">
              <span class="meta-label">保质期</span
              ><span class="meta-value">{{ product.shelfLifeDays || '--' }} 天</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">生产/到期</span>
              <span class="meta-value"
                >{{ formatDate(product.productionDate) }} ~ {{ formatDate(product.expiryDate) }}</span
              >
            </div>
            <div class="meta-item">
              <span class="meta-label">库存</span
              ><span class="meta-value">{{ product.stock }} {{ product.unit }}</span>
            </div>
            <div class="meta-item">
              <span class="meta-label">销量</span><span class="meta-value">已售 {{ product.sales }}</span>
            </div>
          </div>

          <div class="shop-bar">
            <img v-if="isImageRef(product.merchantLogo)" :src="withImageVersion(product.merchantLogo)" class="shop-logo" alt="" aria-hidden="true" />
            <span v-else class="shop-logo"><el-icon><Shop /></el-icon></span>
            <div class="shop-info">
              <div class="shop-name">
                {{ product.merchantName }}
                <el-tag
                  v-if="product.merchantColdChainCertified === 1"
                  type="success"
                  size="small"
                  effect="plain"
                  round
                  >冷链资质</el-tag
                >
                <!-- 店铺故事：该商家配置过宣传页才露出，点击新窗口打开 /promo/?shop=商家id -->
                <button
                  v-if="promoShop"
                  type="button"
                  class="shop-story"
                  @click="openShopStory"
                  >店铺故事 →</button
                >
              </div>
              <div class="shop-desc">平台认证商家 · 产地直供</div>
              <div class="shop-hours">
                <span>线上配送 {{ shopHours?.onlineHoursText || '以门店公告为准' }}</span>
                <span class="shop-hours-dot">·</span>
                <span>
                  到店 {{ shopHours?.offlineHoursText || '以门店公告为准' }}
                  <el-tag
                    v-if="shopHours && shopHours.offlineOpen !== 'UNKNOWN'"
                    size="small"
                    :type="shopHours.offlineOpen === 'OPEN' ? 'success' : 'info'"
                    effect="plain"
                    round
                    >{{ shopHours.offlineOpen === 'OPEN' ? '营业中' : '已打烊' }}</el-tag
                  >
                </span>
              </div>
            </div>
          </div>

          <!-- P2-C2 轻量规格：规格价随选随变；库存仍为商品层共享，不按规格拆分 -->
          <div v-if="specs.length" class="spec-picker">
            <span class="meta-label">规格</span>
            <div class="spec-options">
              <button
                v-for="s in specs"
                :key="s.id"
                type="button"
                class="spec-option"
                :class="{ active: s.id === selectedSpecId, 'spec-off': s.status !== 1 }"
                :disabled="s.status !== 1"
                @click="selectSpec(s)"
              >
                <span
                  >{{ s.specName
                  }}<em v-if="s.status !== 1" class="spec-off-tag">已下架</em></span
                >
                <b>¥{{ formatPrice(s.price) }}</b>
              </button>
            </div>
            <div v-if="selectedSpec?.specAttrs" class="spec-attrs">{{ selectedSpec.specAttrs }}</div>
            <div v-if="hasOffSpec" class="spec-attrs">已下架规格不可购买，请选择在售规格</div>
          </div>

          <div class="actions">
            <div class="qty">
              <span class="meta-label">数量</span>
              <el-input-number v-model="quantity" :min="1" :max="Math.max(product.stock, 1)" size="default" aria-label="购买数量" />
            </div>
            <template v-if="inPresale && product.purchasable">
              <div class="presale-guide">
                <div class="presale-guide-text">
                  该商品正在<b>预售中</b>：预售价更低、到期统一发货，暂不支持直接购买
                </div>
                <el-button type="warning" size="large" round @click="goPresale()">
                  去预售预约
                </el-button>
              </div>
            </template>
            <template v-else>
              <el-button
                type="primary"
                plain
                size="large"
                round
                :disabled="!product.purchasable || specs.length > 0"
                @click="onAddCart"
                >加入购物车</el-button
              >
              <el-button size="large" round class="buy-btn" :disabled="!product.purchasable" @click="onBuyNow"
                >立即购买</el-button
              >
            </template>
            <span v-if="specs.length" class="spec-cart-hint">多规格商品请选规格后直接购买</span>
            <el-button size="large" round class="ai-btn" @click="openAi">问问 AI</el-button>
            <el-button
              size="large"
              round
              class="ai-btn"
              :type="inCompare ? 'success' : 'default'"
              @click="toggleCompare"
              >{{ inCompare ? '已加入对比' : '加入对比' }}</el-button>
            <el-button size="large" round text class="copy-link-btn" @click="copyProductLink">
              <el-icon><Share /></el-icon>
              复制链接
            </el-button>
          </div>
        </div>
      </div>

      <!-- D3 品质溯源：产地/标重/效期/质检报告/冷链温控曲线，一处看全 -->
      <el-card
        v-if="product.originPlace || displaySpecWeight || hasQualityReport || product.coldChainRequired === 1"
        class="desc-card custom-card"
      >
        <template #header><span class="desc-title">品质溯源</span></template>
        <div class="trace-grid">
          <div v-if="product.originPlace" class="trace-item">
            <span class="trace-label">产地溯源</span>
            <span class="trace-value">{{ product.originPlace }}</span>
          </div>
          <div v-if="displaySpecWeight" class="trace-item">
            <span class="trace-label">标重承诺</span>
            <span class="trace-value"
              >{{ displaySpecWeight }}g<template v-if="product.weightTolerance"
                >（允许 ±{{ (product.weightTolerance * 100).toFixed(0) }}%，缺重自动补差）</template
              ></span
            >
          </div>
          <div v-if="product.shelfLifeDays" class="trace-item">
            <span class="trace-label">保质期</span>
            <span class="trace-value">{{ product.shelfLifeDays }} 天</span>
          </div>
          <div v-if="product.productionDate || product.expiryDate" class="trace-item">
            <span class="trace-label">生产 / 到期</span>
            <span class="trace-value"
              >{{ formatDate(product.productionDate) }} ~ {{ formatDate(product.expiryDate) }}</span
            >
          </div>
          <div v-if="hasQualityReport" class="trace-item">
            <span class="trace-label">质检报告</span>
            <span class="trace-value">
              <template v-if="isPdf(product.qualityReportUrl)">
                <a :href="product.qualityReportUrl" target="_blank" class="report-pdf-link">
                  <span class="pdf-badge">PDF</span> {{ product.qualityReportName || '点击查看报告' }}
                </a>
              </template>
              <template v-else>
                <el-image
                  :src="withImageVersion(product.qualityReportUrl)"
                  :preview-src-list="[withImageVersion(product.qualityReportUrl)]"
                  fit="cover"
                  class="report-img"
                />
                <span class="report-name">{{ product.qualityReportName || '点击查看报告' }}</span>
              </template>
            </span>
          </div>
        </div>
        <!-- 冷链温控曲线：展示最近采样温度波动，让「看得见的新鲜」可验证 -->
        <template v-if="product.coldChainRequired === 1">
          <el-divider content-position="left">冷链温控记录（最近采样）</el-divider>
          <div v-if="tempRecords.length > 1" class="temp-chart">
            <svg :viewBox="`0 0 680 ${tempChartHeight}`" preserveAspectRatio="none" class="temp-svg">
              <!-- 温区参考带 -->
              <rect
                v-if="tempZoneBand"
                :x="tempChartPad"
                :y="tempZoneBand.y"
                :width="680 - tempChartPad * 2"
                :height="tempZoneBand.h"
                fill="#e6f4ef"
              />
              <polyline
                :points="tempPolyline"
                fill="none"
                stroke="#0e9f6e"
                stroke-width="2"
                stroke-linejoin="round"
                stroke-linecap="round"
              />
              <circle
                v-for="(pt, i) in tempPoints"
                :key="i"
                :cx="pt.x"
                :cy="pt.y"
                r="2.5"
                fill="#0e9f6e"
              />
            </svg>
            <div class="temp-axis">
              <span>{{ tempRecords[0]?.recordedAt?.slice(5, 16) }}</span>
              <span class="temp-zone-tag">{{ zoneText }}</span>
              <span>{{ tempRecords[tempRecords.length - 1]?.recordedAt?.slice(5, 16) }}</span>
            </div>
          </div>
          <el-empty v-else description="温控采样采集中" :image-size="40" />
        </template>
      </el-card>

      <!-- 详情描述 -->
      <el-card class="desc-card custom-card">
        <template #header><span class="desc-title">商品详情</span></template>
        <p class="desc-content">{{ product.description }}</p>
      </el-card>

      <!-- 商品评价 -->
      <el-card class="desc-card custom-card">
        <template #header>
          <div class="review-header">
            <span class="desc-title">商品评价（{{ reviewSummary.totalCount || 0 }}）</span>
            <span class="review-rate" v-if="reviewSummary.totalCount">
              好评率 {{ reviewSummary.goodRate }}% · 平均 {{ reviewSummary.avgRating }} 分
            </span>
          </div>
        </template>
        <div v-if="reviewsError" class="review-error" role="alert">
          <span>{{ reviewsError }}</span>
          <el-button size="small" @click="loadReviews">重试</el-button>
        </div>
        <div v-else-if="reviewSummary.totalCount" class="review-body">
          <div class="review-summary">
            <div class="review-score">
              <span class="score">{{ reviewSummary.avgRating }}</span>
              <span class="score-label">综合评分</span>
            </div>
            <div class="review-dist">
              <div class="dist-row">
                <span>5 星</span
                ><el-progress
                  :percentage="distPercent(reviewSummary.star5)"
                  :color="STAR_RAMP[0]"
                  :stroke-width="8"
                  :aria-label="'5 星评价占比 ' + distPercent(reviewSummary.star5) + '%'"
                /><span class="dist-count">{{ reviewSummary.star5 }}</span>
              </div>
              <div class="dist-row">
                <span>4 星</span
                ><el-progress
                  :percentage="distPercent(reviewSummary.star4)"
                  :color="STAR_RAMP[1]"
                  :stroke-width="8"
                  :aria-label="'4 星评价占比 ' + distPercent(reviewSummary.star4) + '%'"
                /><span class="dist-count">{{ reviewSummary.star4 }}</span>
              </div>
              <div class="dist-row">
                <span>3 星</span
                ><el-progress
                  :percentage="distPercent(reviewSummary.star3)"
                  :color="STAR_RAMP[2]"
                  :stroke-width="8"
                  :aria-label="'3 星评价占比 ' + distPercent(reviewSummary.star3) + '%'"
                /><span class="dist-count">{{ reviewSummary.star3 }}</span>
              </div>
              <div class="dist-row">
                <span>2 星</span
                ><el-progress
                  :percentage="distPercent(reviewSummary.star2)"
                  :color="STAR_RAMP[3]"
                  :stroke-width="8"
                  :aria-label="'2 星评价占比 ' + distPercent(reviewSummary.star2) + '%'"
                /><span class="dist-count">{{ reviewSummary.star2 }}</span>
              </div>
              <div class="dist-row">
                <span>1 星</span
                ><el-progress
                  :percentage="distPercent(reviewSummary.star1)"
                  :color="STAR_RAMP[4]"
                  :stroke-width="8"
                  :aria-label="'1 星评价占比 ' + distPercent(reviewSummary.star1) + '%'"
                /><span class="dist-count">{{ reviewSummary.star1 }}</span>
              </div>
            </div>
          </div>
          <div class="review-list" v-loading="reviewsLoading">
            <div v-for="rv in reviews" :key="rv.id" class="review-item">
              <div class="review-user">
                <el-avatar :size="28">{{ (rv.userNickname || 'U').charAt(0) }}</el-avatar>
                <span class="review-nickname">{{ rv.userNickname }}</span>
                <el-rate :model-value="rv.rating" disabled size="small" />
              </div>
              <p class="review-content">{{ rv.content }}</p>
              <div class="review-time">
                {{ formatTime(rv.createdAt) }}<span v-if="rv.reply" class="review-reply">商家回复：{{ rv.reply }}</span>
              </div>
            </div>
            <el-empty v-if="!reviewsLoading && !reviews.length" description="暂无评价" :image-size="50" />
          </div>
          <div class="review-pagination" v-if="reviewTotal > reviewSize">
            <el-pagination
              background
              layout="prev, pager, next"
              :current-page="reviewPage"
              :page-size="reviewSize"
              :total="reviewTotal"
              @current-change="onReviewPageChange"
            />
          </div>
        </div>
        <el-empty
          v-else-if="!reviewsLoading"
          description="暂无评价，购买后可发表第一条评价"
          :image-size="60"
        />
      </el-card>

      <!-- 相似推荐（智能推荐：同分类 + 同新鲜度 + 价格相近 + 热销加权） -->
      <div class="related" v-if="relatedList.length">
        <h2 class="section-title">
          相似推荐
          <el-tag size="small" type="success" effect="plain" class="rec-tag">智能推荐</el-tag>
        </h2>
        <el-row :gutter="16">
          <el-col v-for="item in relatedList" :key="item.id" :xs="12" :sm="8" :md="6">
            <el-card
              class="related-card custom-card"
              shadow="hover"
              @click="$router.push(`/product/${item.id}`)"
            >
              <div class="related-image" :class="imageClass(item)">
                <LazyImg :src="item.mainImage" class="prod-img" alt="" />
              </div>
              <div class="related-name">{{ item.name }}</div>
              <div class="related-price">
                <span class="price-symbol">¥</span><span class="price">{{ formatPrice(item.price) }}</span>
                <span class="unit">/{{ item.unit }}</span>
              </div>
              <div v-if="item.recommendReason" class="related-reason">{{ item.recommendReason }}</div>
            </el-card>
          </el-col>
        </el-row>
      </div>
    </template>

    <div v-else-if="!loading && loadErrorText" class="detail-error" role="alert">
      <div class="de-icon" aria-hidden="true">!</div>
      <h3 class="de-title">{{ loadErrorTitle }}</h3>
      <p class="de-desc">{{ loadErrorText }}</p>
      <div class="de-actions">
        <el-button type="primary" @click="load">重试</el-button>
        <el-button @click="$router.push('/products')">去逛逛</el-button>
      </div>
    </div>

    <el-empty v-else-if="!loading" description="商品不存在或已下架">
      <el-button type="primary" @click="$router.push('/products')">去逛逛</el-button>
    </el-empty>

    <!-- AI 助手：带商品上下文的站内问答（对标盒马 AIAsk 的入口参数设计） -->
    <el-dialog v-model="aiVisible" title="AI 助手" width="520px" append-to-body>
      <div v-if="product" class="ai-context">正在咨询：「{{ product.name }}」</div>
      <div class="ai-chat">
        <div v-for="(m, i) in aiMessages" :key="i" :class="['ai-msg', m.role]">
          <div class="ai-bubble">
            <span v-if="m.role === 'ai' && m.source" class="ai-source-tag">{{
              m.source === 'llm' ? 'AI 大模型' : '规则引擎'
            }}</span>
            {{ m.text }}
          </div>
        </div>
      </div>
      <div class="ai-ask-row">
        <el-input
          v-model="aiQuestion"
          placeholder="例如：这个怎么保存？多久能送到？"
          maxlength="200"
          show-word-limit
          @keyup.enter="onAiAsk"
        />
        <el-button type="primary" :loading="aiLoading" @click="onAiAsk">发送</el-button>
      </div>
      <div v-if="aiSuggestions.length" class="ai-suggestions">
        <el-tag
          v-for="s in aiSuggestions"
          :key="s"
          size="small"
          class="ai-sug"
          @click="askSuggestion(s)"
          >{{ s }}</el-tag
        >
      </div>
      <template #footer><el-button @click="aiVisible = false">关闭</el-button></template>
    </el-dialog>

    <!-- 对比浮条：已选商品跨页保留，随时去对比 -->
    <div v-if="compareIds.length" class="compare-bar">
      <span class="cb-text">已选 {{ compareIds.length }} 件商品</span>
      <el-button size="small" type="primary" :disabled="compareIds.length < 2" @click="goCompare"
        >去对比</el-button
      >
      <el-button size="small" text @click="clearCompareIds">清空</el-button>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { productDetail, productRecommend, productColdChain } from '@/api/product'
import { presaleList } from '@/api/presale'
import { cartAdd } from '@/api/cart'
import { recordBehavior } from '@/api/behavior'
import { aiAsk } from '@/api/ai'
import { getCompareIds, addCompare, removeCompare, clearCompare } from '@/utils/compare'
import { pageUrl, shareLink } from '@/utils/shareLink'
import { humanError, errorKind } from '@/utils/error'
import { productReviews } from '@/api/review'
import { useUserStore } from '@/stores/user'
import { formatTime } from '@/utils/formatTime'
import { memberInfo } from '@/api/member'
import { publicPromoShops, publicShopHours } from '@/api/promo'
import { addressList } from '@/api/address'
import { orderEligibility } from '@/api/order'
import LazyImg from '@/components/LazyImg.vue'
import { STAR_RAMP } from '@/utils/brandPalette'
import { isImageRef, withImageVersion } from '@/utils/productImage'
import { DELIVERY_POLICY, isFilled, SITE_NAME, SITE_URL } from '@/config/siteInfo'
import { absoluteUrl, applyJsonLd, breadcrumbNode, organizationNode, removeJsonLd } from '@/seo/jsonLd'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

/**
 * 半小时达履约细则：只输出已填真值的条目。
 * alertThreshold 目前仍是占位，整条「运力预警」不渲染，避免页面上出现方括号占位。
 */
const deliveryPolicyItems = computed(() => {
  const items = []
  if (isFilled(DELIVERY_POLICY.compensationRule)) {
    items.push({ label: '超时补偿', text: String(DELIVERY_POLICY.compensationRule).trim() })
  }
  if (isFilled(DELIVERY_POLICY.alertThreshold)) {
    items.push({ label: '运力预警', text: String(DELIVERY_POLICY.alertThreshold).trim() })
  }
  if (isFilled(DELIVERY_POLICY.slotPolicy)) {
    items.push({ label: '配送时段', text: String(DELIVERY_POLICY.slotPolicy).trim() })
  }
  return items
})

// 行为埋点（旁路能力）：仅登录用户上报，失败静默
function track(type, source) {
  if (!userStore.isLoggedIn || !product.value?.id) return
  recordBehavior({ productId: product.value.id, type, source }).catch(() => {})
}

// ==================== AI 助手（带商品上下文的站内问答） ====================
const aiVisible = ref(false)
const aiQuestion = ref('')
const aiLoading = ref(false)
const aiMessages = ref([])
const aiSuggestions = ref([])
const aiSessionId = ref(newSessionId())
const aiQuestionSeq = ref(0)

function newSessionId() {
  try {
    if (typeof crypto !== 'undefined' && crypto.randomUUID) return crypto.randomUUID()
  } catch (e) {
    // 非安全上下文兜底
  }
  return `s-${Date.now()}-${Math.random().toString(16).slice(2, 10)}`
}

function openAi() {
  if (!aiMessages.value.length) {
    aiMessages.value = [
      { role: 'ai', text: '你好，我是鲜达 AI 助手：可以问我这件商品的保鲜方法、配送时效、优惠活动或售后规则。' }
    ]
    aiSuggestions.value = ['这个怎么保存？', '多久能送到？', '有优惠吗？', '今晚吃什么？']
  }
  aiVisible.value = true
}

async function onAiAsk() {
  const q = aiQuestion.value.trim()
  if (!q) {
    ElMessage.warning('请先输入你的问题')
    return
  }
  if (!userStore.isLoggedIn) {
    ElMessage.warning('登录后才能使用 AI 助手')
    return
  }
  aiMessages.value.push({ role: 'user', text: q })
  aiQuestion.value = ''
  aiLoading.value = true
  try {
    const res = await aiAsk({
      question: q,
      entry: 'product_detail',
      productId: product.value?.id,
      sessionId: aiSessionId.value,
      questionId: `q-${++aiQuestionSeq.value}`
    })
    const data = res.data || {}
    aiMessages.value.push({
      role: 'ai',
      text: data.answer || '暂时没有找到答案，请换个问法试试。',
      source: data.source
    })
    aiSuggestions.value = data.suggestions || []
  } catch (e) {
    aiMessages.value.push({ role: 'ai', text: e?.message || 'AI 助手开小差了，请稍后再试。' })
  } finally {
    aiLoading.value = false
  }
}

function askSuggestion(s) {
  aiQuestion.value = s
  onAiAsk()
}

// ==================== 商品对比（localStorage 跨页保留，最多 4 件） ====================
const compareIds = ref(getCompareIds())
const inCompare = computed(() => !!product.value && compareIds.value.includes(product.value.id))

function toggleCompare() {
  if (!product.value) return
  if (inCompare.value) {
    compareIds.value = removeCompare(product.value.id)
    ElMessage.info('已移出对比')
    return
  }
  const r = addCompare(product.value.id)
  compareIds.value = r.ids
  if (r.full) {
    ElMessage.warning('最多同时对比 4 件商品')
  } else if (r.added) {
    ElMessage.success(`已加入对比（${r.ids.length}/4）`)
  }
}
function goCompare() {
  if (compareIds.value.length < 2) {
    ElMessage.warning('至少选择 2 件商品才能对比')
    return
  }
  router.push({ name: 'Compare', query: { ids: compareIds.value.join(',') } })
}
function clearCompareIds() {
  compareIds.value = clearCompare()
}

const product = ref(null)

// 到店场景：门店详情（商品详情页店铺信息栏）展示线上/线下双时段与到店营业状态；
// 接口未返回或门店不存在时静默降级为「以门店公告为准」，不阻断商品浏览
const shopHours = ref(null)
async function loadShopHours() {
  shopHours.value = null
  if (!product.value?.merchantId) return
  try {
    const res = await publicShopHours(product.value.merchantId)
    shopHours.value = res.data || null
  } catch (e) {
    shopHours.value = null
  }
}

// 店铺故事：本商品所属商家若已配置宣传页（/promo/?shop=商家id），店铺信息栏露出入口
const promoShop = ref(null)
async function loadPromoShop() {
  try {
    const res = await publicPromoShops()
    const list = res.data || []
    promoShop.value = list.find((s) => s.id === product.value?.merchantId && s.hasPromo) || null
  } catch (e) {
    promoShop.value = null
  }
}
function openShopStory() {
  if (promoShop.value) window.open(`/promo/?shop=${promoShop.value.id}`, '_blank')
}
const loading = ref(true)
const inPresale = ref(false)
/** 当前商品命中的预售活动：用于「去预售预约」带上它所属场次，而不是落到默认预订中场 */
const presaleTarget = ref(null)
const quantity = ref(1)

// P2-C2 轻量规格：规格价优先于商品价；有规格但未选中在售规格时不再回落基础价（显示「-」）
const specs = computed(() => product.value?.specs || [])
const selectedSpecId = ref(null)
const selectedSpec = computed(() => specs.value.find((s) => s.id === selectedSpecId.value) || null)
const hasOffSpec = computed(() => specs.value.some((s) => s.status !== 1))
const displayPrice = computed(() => {
  if (selectedSpec.value) return Number(selectedSpec.value.price || 0)
  return specs.value.length ? null : Number(product.value?.price || 0)
})
const displayOriginalPrice = computed(() => {
  if (selectedSpec.value) return selectedSpec.value.originalPrice
  return specs.value.length ? null : product.value?.originalPrice
})
const displaySpecWeight = computed(() => {
  if (selectedSpec.value) return selectedSpec.value.specWeight
  return specs.value.length ? null : product.value?.specWeight
})

/** 规格失效提示：?specId= 指向已下架/不存在的规格时展示，避免按基础价结算 */
const specInvalid = ref('')

/** 详情请求失败（非 404）：与「商品不存在或已下架」的真正空态区分 */
const loadErrorText = ref('')
const loadErrorKind = ref('')
const DETAIL_ERROR_TITLE = {
  offline: '网络已断开',
  timeout: '请求超时',
  server: '服务暂时不可用',
  network: '网络异常',
  unauthorized: '登录已过期',
  forbidden: '没有访问权限'
}
const loadErrorTitle = computed(() => DETAIL_ERROR_TITLE[loadErrorKind.value] || '商品加载失败')

function selectSpec(s) {
  if (s.status !== 1) return
  selectedSpecId.value = s.id
}

// 相似推荐：走智能推荐接口（带推荐理由），无结果时回退到详情接口的相关推荐
const recommends = ref([])
const relatedList = computed(() =>
  recommends.value.length ? recommends.value : product.value?.relatedProducts || []
)

async function loadRelated() {
  try {
    const res = await productRecommend({ productId: route.params.id, limit: 4 })
    recommends.value = res.data || []
  } catch (e) {
    recommends.value = []
  }
}

// 评价区
const reviewSummary = ref({})
const reviews = ref([])
const reviewsLoading = ref(false)
const reviewsError = ref('')
const reviewPage = ref(1)
const reviewSize = ref(10)
const reviewTotal = ref(0)

async function loadReviews() {
  if (!product.value) return
  reviewsLoading.value = true
  reviewsError.value = ''
  try {
    const res = await productReviews(product.value.id, { page: reviewPage.value, size: reviewSize.value })
    reviewSummary.value = res.data?.summary || {}
    reviews.value = res.data?.records || []
    reviewTotal.value = Number(res.data?.total || 0)
  } catch (e) {
    // 评价加载失败要单独提示，不能落到「暂无评价」
    reviewSummary.value = {}
    reviews.value = []
    reviewTotal.value = 0
    reviewsError.value = humanError(e, '评价加载失败，请稍后重试')
  } finally {
    reviewsLoading.value = false
  }
}

function onReviewPageChange(p) {
  reviewPage.value = p
  loadReviews()
}

function distPercent(count) {
  const total = Number(reviewSummary.value.totalCount || 0)
  if (!total || !count) return 0
  return Math.round((Number(count) / total) * 100)
}

/** 商品页结构化数据：Product + Offer + BreadcrumbList（纯静态注入，无第三方依赖） */
function applyProductJsonLd(data) {
  if (!data?.id) {
    removeJsonLd('product')
    return
  }
  const images = [
    ...new Set(
      [data.mainImage, ...(Array.isArray(data.images) ? data.images : [])]
        .filter(Boolean)
        .map((u) => absoluteUrl(withImageVersion(u)))
    )
  ]
  const price = Number(data.price || 0).toFixed(2)
  const inStock =
    data.purchasable !== false && ((data.specs?.length || 0) > 0 || Number(data.stock || 0) > 0)
  applyJsonLd('product', {
    '@context': 'https://schema.org',
    '@graph': [
      {
        '@type': 'Product',
        '@id': `${SITE_URL}/product/${data.id}#product`,
        name: data.name,
        image: images,
        description: data.subtitle || '',
        sku: data.sku || `XD-${data.id}`,
        brand: { '@type': 'Brand', name: organizationNode().name },
        offers: {
          '@type': 'Offer',
          url: absoluteUrl(route.path),
          price,
          priceCurrency: 'CNY',
          availability: inStock
            ? 'https://schema.org/InStock'
            : 'https://schema.org/OutOfStock',
          seller: organizationNode()
        }
      },
      breadcrumbNode([
        { name: '首页', path: '/' },
        {
          name: data.categoryName || '全部商品',
          path: data.categoryId ? `/products?categoryId=${data.categoryId}` : '/products'
        },
        { name: data.name, path: route.path }
      ])
    ]
  })
}

/** 应用详情数据：标题、数量与规格默认选中（优先 URL 指定的在售规格，否则首个在售规格） */
function applyProduct(data, wantedSpecId) {
  product.value = data
  applyProductJsonLd(data)
  // 服务端已按 /product/:id 注入 og:*，这里把标签页标题也换成商品名：
  // 从聊天里点进来、或收藏回去的人，靠标题就能认出是哪件货
  if (data?.name) document.title = `${data.name} - ${SITE_NAME}`
  quantity.value = 1
  const list = data?.specs || []
  const wanted =
    wantedSpecId != null ? list.find((s) => s.id === wantedSpecId && s.status === 1) || null : null
  const firstOnShelf = list.find((s) => s.status === 1) || null
  selectedSpecId.value = wanted ? wanted.id : firstOnShelf ? firstOnShelf.id : null
}

/** 详情失败落盘：只有 404 才展示「不存在」，网络/5xx 展示可重试的错误面板 */
function handleDetailFailure(e) {
  product.value = null
  removeJsonLd('product')
  const kind = errorKind(e)
  loadErrorKind.value = kind
  loadErrorText.value = kind === 'notfound' ? '' : humanError(e, '商品详情加载失败，请稍后重试')
}

/**
 * 配送时效：复用结算页的配送资格接口（GET /orders/eligibility），按商品所属门店 + 默认收货地址判定。
 * 只有拿到 HALF_HOUR 才写「30 分钟内送达」；其余一律按标准配送口径展示，拿不到数据就整条不显示。
 */
const deliveryEta = ref({ state: 'idle', title: '', sub: '' })

/** 半小时达预计送达时刻（与结算页 arrivalPreviewTime 同口径：now + 30 分钟） */
function arrivalClock() {
  const t = new Date(Date.now() + 30 * 60 * 1000)
  const pad = (n) => String(n).padStart(2, '0')
  return `${pad(t.getHours())}:${pad(t.getMinutes())}`
}

/** 降级原因：去掉「已按标准配送」这类与标题重复的尾句 */
function etaReason(e) {
  return String(e?.message || e?.reasonText || '')
    .replace(/，?已按标准配送/g, '')
    .replace(/，?标准配送$/g, '')
    .trim()
}

async function loadDeliveryEta() {
  deliveryEta.value = { state: 'idle', title: '', sub: '' }
  if (!userStore.isLoggedIn || !product.value?.merchantId) return
  try {
    const res = await addressList()
    const list = res.data || []
    const addr = list.find((a) => a.isDefault === 1) || list[0]
    if (!addr) return
    const params = { merchantId: product.value.merchantId, addressId: addr.id }
    // 与下单主链路同口径：冷链商品才参与区县冷链覆盖判定
    if (product.value.coldChainRequired === 1) params.coldChain = true
    const r = await orderEligibility(params)
    const e = r?.data
    if (!e) return
    const place = `${addr.city || ''}${addr.district || ''}`
    if (e.orderable === false) {
      deliveryEta.value = {
        state: 'blocked',
        title: '该收货地址暂不支持配送',
        sub: `${place || '当前地址'} · 可在「我的地址」切换其他地址查看时效`
      }
      return
    }
    if (e.mode === 'HALF_HOUR') {
      const dist = e.distanceKm != null ? ` · 距门店 ${Number(e.distanceKm).toFixed(2)} km` : ''
      deliveryEta.value = {
        state: 'halfhour',
        title: `预计 30 分钟内送达（${arrivalClock()} 前）`,
        sub: `半小时达 · 配送至 ${place}${dist}`
      }
      return
    }
    const reason = etaReason(e)
    deliveryEta.value = {
      state: 'standard',
      title: '标准配送',
      sub: `配送至 ${place}${reason ? ' · ' + reason : ''} · 预计送达时间以结算页为准`
    }
  } catch (err) {
    // 地址或资格接口不可用：不展示任何时效承诺
    deliveryEta.value = { state: 'idle', title: '', sub: '' }
  }
}

async function load() {
  loading.value = true
  specInvalid.value = ''
  loadErrorText.value = ''
  loadErrorKind.value = ''
  product.value = null
  const wantedSpecId = route.query.specId ? Number(route.query.specId) : null
  try {
    // 直接把 URL 上的 specId 交给后端校验：失效规格返回 code=409，而不是静默回落基础价
    const res = await productDetail(route.params.id, wantedSpecId)
    applyProduct(res.data, wantedSpecId)
  } catch (e) {
    const msg = e?.message || ''
    // specId 被 409 拒绝：可能是规格失效，也可能是商品已下架/店铺未过审。
    // 两种情况都要回退到不带 specId 的详情，保留只读展示；只有规格问题才额外提示重选。
    const specRejected = wantedSpecId != null && msg.includes('规格')
    const unavailable = wantedSpecId != null && (msg.includes('已下架') || msg.includes('审核'))
    if (specRejected) specInvalid.value = msg
    if (specRejected || unavailable) {
      try {
        const res = await productDetail(route.params.id)
        applyProduct(res.data, null)
      } catch (e2) {
        handleDetailFailure(e2)
      }
    } else {
      handleDetailFailure(e)
    }
  } finally {
    loading.value = false
  }
  if (!product.value) return
  await Promise.allSettled([
    loadReviews(),
    loadRelated(),
    checkPresale(),
    loadColdChain(),
    loadShopHours(),
    loadDeliveryEta()
  ])
}

/** 商品级深链出口：/product/:id 本身就是可寻址地址，复制后粘出去带标题/价格/主图 */
async function copyProductLink() {
  if (!product.value?.id) return
  await shareLink(ElMessage, pageUrl(`/product/${product.value.id}`), '商品链接')
}

// ==================== D3 品质溯源：冷链温控曲线 ====================
const tempRecords = ref([])
const tempChartHeight = 140
const tempChartPad = 10

/** 仅冷链商品拉取温控采样；失败静默（曲线属增强信息，不阻断详情页） */
async function loadColdChain() {
  tempRecords.value = []
  if (!product.value || product.value.coldChainRequired !== 1) return
  try {
    const res = await productColdChain(product.value.id, 24)
    tempRecords.value = res.data || []
  } catch (e) {
    tempRecords.value = []
  }
}

const ZONE_TEXT = { COLD: '冷藏 0~4℃', FROZEN: '冷冻 ≤-18℃', NORMAL: '常温', AMBIENT: '常温' }
const zoneText = computed(() => ZONE_TEXT[tempRecords.value[0]?.zone] || '温控中')

/** 折线点坐标：x 均分、y 按温度范围线性映射 */
const tempPoints = computed(() => {
  const rs = tempRecords.value
  if (rs.length < 2) return []
  const temps = rs.map((r) => Number(r.temp))
  let min = Math.min(...temps)
  let max = Math.max(...temps)
  if (min === max) {
    min -= 1
    max += 1
  }
  const pad = 14
  const usable = tempChartHeight - pad * 2
  const stepX = (680 - tempChartPad * 2) / (rs.length - 1)
  return rs.map((r, i) => ({
    x: tempChartPad + i * stepX,
    y: pad + usable * (1 - (Number(r.temp) - min) / (max - min))
  }))
})

const tempPolyline = computed(() => tempPoints.value.map((p) => `${p.x},${p.y}`).join(' '))

/** 温区参考带：按记录的温区画出正常范围背景（COLD 0~4 / FROZEN -25~-18） */
const tempZoneBand = computed(() => {
  const rs = tempRecords.value
  if (rs.length < 2) return null
  const temps = rs.map((r) => Number(r.temp))
  let min = Math.min(...temps)
  let max = Math.max(...temps)
  if (min === max) {
    min -= 1
    max += 1
  }
  const bands = { COLD: [0, 4], FROZEN: [-25, -18] }
  const band = bands[rs[0]?.zone]
  if (!band) return null
  const lo = Math.min(Math.max(band[0], min), max)
  const hi = Math.max(Math.min(band[1], max), min)
  const pad = 14
  const usable = tempChartHeight - pad * 2
  const yOf = (t) => pad + usable * (1 - (t - min) / (max - min))
  const y1 = yOf(hi)
  const y2 = yOf(lo)
  return { y: y1, h: Math.max(y2 - y1, 2) }
})

/** 预售判定：当前商品是否处于未结束的预售活动（UPCOMING/ONGOING）→ 隐藏普通购买按钮 */
async function checkPresale() {
  inPresale.value = false
  presaleTarget.value = null
  try {
    const res = await presaleList()
    const now = new Date()
    const matched = (res.data || []).find(
      (a) =>
        Number(a.productId) === Number(route.params.id) &&
        new Date(a.endTime).getTime() > now.getTime()
    )
    inPresale.value = !!matched
    presaleTarget.value = matched || null
  } catch (e) {
    inPresale.value = false
    presaleTarget.value = null
  }
}

/**
 * 去预售预约：带上该商品所属预售活动的场次令牌与商品定位。
 * 不带 session 时活动页会按「预订中」优先落到别的商品的场次（点清远鸡却看到西红柿/榴莲）。
 * 令牌口径与 Promotions.vue 的 sessionToken 一致：YYYYMMDD-HH（本地时区场次整点）。
 */
function goPresale() {
  const a = presaleTarget.value
  if (!a || !a.startTime) {
    router.push('/promotion?type=presale')
    return
  }
  const d = new Date(String(a.startTime).replace(' ', 'T'))
  const pad = (n) => String(n).padStart(2, '0')
  const token = `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}-${pad(d.getHours())}`
  router.push({
    path: '/promotion',
    query: { type: 'presale', session: token, focus: String(a.productId) }
  })
}

async function onAddCart() {
  if (!product.value?.purchasable) {
    ElMessage.warning(product.value?.unavailableReason || '该商品暂不可购买')
    return
  }
  if (specs.value.length) {
    ElMessage.warning('多规格商品请选择规格后直接购买')
    return
  }
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  try {
    await cartAdd({ productId: product.value.id, quantity: quantity.value })
    track('CART', 'detail')
    ElMessage.success(`已加入购物车：${product.value.name} x${quantity.value}`)
  } catch (e) {
    // 库存不足等错误由拦截器统一提示
  }
}

function onBuyNow() {
  if (!product.value?.purchasable) {
    ElMessage.warning(product.value?.unavailableReason || '该商品暂不可购买')
    return
  }
  if (specs.value.length && !selectedSpec.value) {
    ElMessage.warning('请选择在售规格后再购买')
    return
  }
  if (!userStore.isLoggedIn) {
    ElMessage.warning('请先登录')
    router.push('/login')
    return
  }
  const query = { productId: product.value.id, quantity: quantity.value }
  if (selectedSpecId.value) query.specId = selectedSpecId.value
  router.push({ path: '/order/confirm', query })
}

function imageClass(item) {
  return {
    'img-fresh': item.freshnessLevel === 'FRESH',
    'img-cold': item.freshnessLevel === 'COLD',
    'img-frozen': item.freshnessLevel === 'FROZEN'
  }
}
function freshnessText(level) {
  return { FRESH: '生鲜', COLD: '冰鲜', FROZEN: '冷冻' }[level] || '生鲜'
}
function freshnessTagType(level) {
  return { FRESH: 'success', COLD: 'primary', FROZEN: 'info' }[level] || 'success'
}
/** 等级后的一句话释义：比 tooltip 更直白，扫一眼就知道差别 */
function freshnessExplain(level) {
  return (
    {
      FRESH: '当日到店短保鲜品',
      COLD: '0–4℃ 冷链锁鲜',
      FROZEN: '-18℃ 冻品，解冻后当日食用'
    }[level] || '按温区与保质期分级'
  )
}
function freshnessDesc(level) {
  return (
    {
      FRESH: '生鲜等级：短保鲜品，建议尽快食用',
      COLD: '冰鲜等级：0–4℃ 冷链运输，锁住鲜度',
      FROZEN: '冷冻等级：-18℃ 冻品，解冻后请当日食用'
    }[level] || '按温区与保质期划分的新鲜度等级'
  )
}
function formatPrice(v) {
  return v == null ? '-' : Number(v).toFixed(2)
}
function formatRate(rate) {
  return rate == null
    ? ''
    : Number(rate * 10)
        .toFixed(1)
        .replace(/\.0$/, '')
}
function formatDate(d) {
  return d || '--'
}
/** 判断质检报告是否为 PDF（按访问路径后缀） */
function isPdf(url) {
  return /\.pdf$/i.test(url || '')
}
/**
 * 质检报告是否展示：部分商品把商品图本身填进了 quality_report_url，
 * 详情页会重复出现同一张商品照片；为空或与主图相同时整块不渲染。
 */
const hasQualityReport = computed(() => {
  const report = product.value?.qualityReportUrl
  if (!report) return false
  const main = product.value?.mainImage
  if (!main) return true
  const normalize = (url) =>
    String(url)
      .split('?')[0]
      .split('#')[0]
      .replace(/^https?:\/\/[^/]+/i, '')
  return normalize(report) !== normalize(main)
})

const memberData = ref(null)
const memberRate = computed(() => Number(memberData.value?.discountRate || 1))
const memberLevelName = computed(() => memberData.value?.levelName || '')
const memberRateLabel = computed(() => (memberRate.value * 10).toFixed(1).replace(/\.0$/, ''))
/**
 * 会员价取整与后端 PromotionServiceImpl 完全一致：BigDecimal base×rate 后 HALF_UP 到 2 位。
 * 直接 base×rate 再用 toFixed(2) 会受二进制浮点影响（如 39.90×0.95 显示 37.90 而结算是 37.91），
 * 这里用「分」为单位的整数运算复刻 HALF_UP，保证详情页与结算页同一口径。
 */
function memberPriceRounded(base, rate) {
  const cents = Math.round(Number(base) * 100)
  const rateStr = String(Number(rate))
  const decimals = (rateStr.split('.')[1] || '').length
  const den = 10 ** decimals
  const num = Math.round(Number(rate) * den)
  return Math.floor((cents * num + den / 2) / den) / 100
}
const memberPrice = computed(() => memberPriceRounded(displayPrice.value, memberRate.value))

async function loadMember() {
  if (!userStore.isLoggedIn) return
  try {
    const res = await memberInfo()
    memberData.value = res.data
  } catch (e) {
    // 会员信息属可选增强：接口失败时不展示会员价，不影响下单
    memberData.value = null
  }
}

// 同路由切换商品（相似推荐、对比栏跳转）不会重建组件，必须在参数变化时重新加载；
// 用 watch 而不是给 router-view 加 key，避免整棵组件树销毁重建的性能开销。
watch(
  () => route.params.id,
  async () => {
    await load()
    track('CLICK', 'detail')
  },
  { immediate: true }
)

onMounted(() => {
  loadMember()
})

// 商品数据异步到达后再匹配宣传页：首屏 onMounted 时 product 可能还是空，直接调用会永久漏掉入口
watch(
  () => product.value?.merchantId,
  (mid) => {
    if (mid) loadPromoShop()
  },
  { immediate: true }
)

onUnmounted(() => {
  removeJsonLd('product')
})
</script>

<style scoped>
/* 详情请求失败：与「商品不存在或已下架」空态区分，提供重试入口 */
.detail-error {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 56px 20px;
  border: 1px solid #f3d6c6;
  border-radius: 12px;
  background: #fdf6f0;
  text-align: center;
}
.de-icon {
  width: 44px;
  height: 44px;
  border-radius: 50%;
  background: #fbe3d3;
  color: #b45309;
  font-size: 22px;
  font-weight: 700;
  line-height: 44px;
}
.de-title {
  font-size: 18px;
  font-weight: 600;
  color: #b45309;
}
.de-desc {
  max-width: 460px;
  font-size: 14px;
  line-height: 1.7;
  color: #7c5b42;
  word-break: break-all;
}
.de-actions {
  display: flex;
  gap: 10px;
  margin-top: 8px;
}
.review-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border: 1px solid #f3d6c6;
  border-radius: 8px;
  background: #fdf6f0;
  font-size: 13px;
  color: #7c5b42;
}
.breadcrumb {
  margin-bottom: 16px;
}
.presale-guide {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  padding: 10px 16px;
  border-radius: var(--radius-md);
  background: linear-gradient(120deg, var(--amber-tint-soft), var(--accent-tint-deep));
  border: 1px solid var(--accent-border-warm);
}
.presale-guide-text {
  font-size: var(--fs-sm);
  color: var(--brand-accent-text);
}
.presale-guide-text b {
  color: var(--brand-accent-deep);
}

.detail-layout {
  display: flex;
  gap: 16px;
  align-items: flex-start;
}

.gallery {
  width: 420px;
  flex-shrink: 0;
  padding: 16px;
}

.main-image {
  aspect-ratio: 1 / 1;
  height: auto;
  padding: 10px;
  border-radius: var(--radius-md);
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
  overflow: hidden;
}

.main-image .emoji {
  font-size: 140px;
  line-height: 1;
}
.main-image .prod-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  display: block;
}

.img-fresh {
  background: linear-gradient(135deg, var(--tint-fresh-from), var(--tint-fresh-to));
}
.img-cold {
  background: linear-gradient(135deg, var(--teal-tint-bg), var(--teal-tint));
}
.img-frozen {
  background: linear-gradient(135deg, var(--tint-frozen-from), var(--tint-frozen-to));
}

.discount-tag {
  position: absolute;
  top: 12px;
  left: 12px;
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-accent-deep));
  border: none;
  color: var(--text-invert);
  font-weight: 600;
  box-shadow: var(--shadow-accent);
}

.thumbs {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}

.thumb {
  width: 68px;
  height: 68px;
  border-radius: var(--radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  border: 2px solid transparent;
  background: var(--bg-card);
  overflow: hidden;
  transition:
    border-color var(--transition-fast),
    transform var(--transition-fast);
}
.thumb:hover {
  transform: translateY(-1px);
  border-color: var(--el-color-primary-light-5);
}

.thumb:hover {
  border-color: var(--el-color-primary);
}

.emoji-sm {
  font-size: var(--fs-3xl);
}
.thumb .prod-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  display: block;
}

.info {
  flex: 1;
  min-width: 0;
  padding: 20px 24px;
}

.title {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--text-1);
  margin-bottom: 6px;
}

.subtitle {
  font-size: var(--fs-sm);
  color: var(--brand-green);
  margin-bottom: 14px;
}

.price-panel {
  background: linear-gradient(90deg, var(--red-tint-soft), var(--bg-card));
  border-radius: var(--radius-md);
  padding: 14px 16px;
  margin-bottom: 16px;
}

/* 配送时效条：半小时达 / 标准配送 / 不可配送三态，同一行高不撑版面 */
.eta-strip {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  margin-bottom: 4px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-1);
  background: var(--green-tint-soft);
}

.eta-strip.eta-standard {
  background: var(--bg-soft, #f7f9f8);
}

.eta-strip.eta-blocked {
  background: var(--amber-tint-soft, #fff7e6);
  border-color: var(--accent-border-warm, rgba(245, 158, 11, 0.28));
}

.eta-icon {
  flex: none;
  font-size: 18px;
  color: var(--brand-green);
}

.eta-strip.eta-blocked .eta-icon {
  color: var(--brand-accent-text);
}

.eta-body {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
  flex-wrap: wrap;
}

.eta-title {
  font-size: var(--fs-sm);
  font-weight: 700;
  color: var(--text-1);
  white-space: nowrap;
}

.eta-sub {
  font-size: var(--fs-xs);
  color: var(--text-3);
  min-width: 0;
}

/* 履约细则：一行一条，视觉克制，不抢价格与主图 */
.delivery-policy {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  margin: 2px 0 6px;
  padding: 0;
  list-style: none;
}

.delivery-policy li {
  display: inline-flex;
  align-items: baseline;
  gap: 2px;
  font-size: var(--fs-xs);
  line-height: 1.5;
  color: var(--text-3);
}

.delivery-policy .dp-k {
  font-weight: 600;
  color: var(--text-2);
}

.delivery-policy .dp-k::after {
  content: '：';
}

/* 新鲜度释义：跟在等级标签后，窄屏自动换行 */
.fresh-explain {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.4;
}

.price-row {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.price-label {
  font-size: var(--fs-sm);
  color: var(--brand-price);
  margin-right: 6px;
}

.price-symbol {
  color: var(--brand-price);
  font-size: var(--fs-md);
  font-weight: 700;
}

.price {
  color: var(--brand-price);
  font-size: 34px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
}

.original-price {
  font-size: var(--fs-base);
  color: var(--text-4);
  margin-left: 8px;
}

.price-meta {
  margin-top: 6px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.member-price-hint {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--brand-price);
}

.meta-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 10px 16px;
  padding: 14px 0;
  border-top: 1px solid var(--border-1);
  border-bottom: 1px solid var(--border-1);
}

.meta-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
}

.meta-label {
  color: var(--text-4);
  white-space: nowrap;
}

.meta-value {
  color: var(--text-1);
}

.shop-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 0;
  border-bottom: 1px solid var(--border-1);
}

.shop-logo {
  flex: none;
  width: 36px;
  height: 36px;
  border-radius: var(--radius-md);
  object-fit: cover;
  font-size: 36px;
}

.shop-name {
  font-size: var(--fs-base);
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 6px;
}

/* 店铺故事入口：轻量文字链，不抢购买动线 */
.shop-story {
  font-size: var(--fs-xs);
  font-weight: 400;
  color: var(--el-color-primary);
  text-decoration: none;
  /* 原为 <a href="javascript:;">：严格 CSP（script-src 无 unsafe-inline）下点击会报
     javascript: 导航被拦截；改语义化 button 并抹平默认按钮样式 */
  background: none;
  border: 0;
  padding: 0;
  cursor: pointer;
  font-family: inherit;
}
.shop-story:hover {
  text-decoration: underline;
}

.shop-desc {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 2px;
}

/* 到店营业时段：线上/线下两组独立展示，不打乱店铺信息栏 */
.shop-hours {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 4px;
  font-size: var(--fs-xs);
  color: var(--text-3);
}

.shop-hours-dot {
  color: var(--text-4);
}

.actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-top: 18px;
  flex-wrap: wrap;
}

.qty {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* P2-C2 轻量规格：可点选规格块，选中态跟随品牌色；库存仍按商品共享 */
.spec-picker {
  margin-top: 16px;
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--bg-soft, #f7f8fa);
  border: 1px solid var(--line-soft, #eceff3);
}
.spec-options {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
}
.spec-option {
  display: inline-flex;
  align-items: baseline;
  gap: 8px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid var(--line, #dfe3e8);
  background: var(--bg-card, #fff);
  color: var(--text-main, #333);
  cursor: pointer;
  transition: all 0.18s ease;
}
.spec-option b {
  color: var(--brand-price);
  font-weight: 700;
}
.spec-option.active {
  border-color: var(--brand-price);
  background: #ff6b4a14;
  box-shadow: 0 0 0 1px var(--brand-price) inset;
}
.spec-attrs {
  margin-top: 10px;
  font-size: 12px;
  color: var(--text-muted, #8a9099);
}
/* 失效规格：标灰、禁止点击，避免误选后按基础价成交 */
.spec-option:disabled,
.spec-option.spec-off {
  opacity: 0.55;
  cursor: not-allowed;
  background: var(--bg-soft, #f7f8fa);
}
.spec-option.spec-off b {
  text-decoration: line-through;
}
.spec-off-tag {
  margin-left: 6px;
  font-style: normal;
  font-size: 11px;
  color: var(--text-muted, #8a9099);
}
/* 可见性/规格失效提示：与页头留白，不打断购买动线 */
.unavailable-alert,
.spec-invalid-alert {
  margin-bottom: 16px;
}
.spec-cart-hint {
  font-size: 12px;
  color: var(--text-muted, #8a9099);
}

/* 立即购买：价格红实底强引导 */
.buy-btn {
  background: linear-gradient(120deg, var(--brand-accent), var(--brand-price));
  border: none;
  color: var(--text-invert);
  font-weight: 700;
  padding: 0 30px;
  box-shadow: var(--shadow-danger);
  transition: all var(--transition-fast);
}
.buy-btn:hover {
  background: linear-gradient(120deg, var(--amber-mid), var(--red-400));
  transform: translateY(-1px);
  box-shadow: var(--shadow-danger-hover);
}

/* AI 助手：辅助入口，弱于购买主按钮 */
.ai-btn {
  border-style: dashed;
}
.ai-context {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
}
.ai-chat {
  max-height: 260px;
  overflow-y: auto;
  padding: 4px 2px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ai-msg {
  display: flex;
}
.ai-msg.user {
  justify-content: flex-end;
}
.ai-bubble {
  max-width: 82%;
  padding: 8px 12px;
  border-radius: var(--radius-md);
  font-size: var(--fs-sm);
  line-height: var(--lh-base);
  background: var(--bg-subtle);
  color: var(--text-1);
  white-space: pre-wrap;
}
.ai-msg.user .ai-bubble {
  background: var(--brand-accent);
  color: var(--text-invert);
}
.ai-source-tag {
  display: inline-block;
  margin-right: 6px;
  padding: 0 6px;
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  line-height: 18px;
  color: var(--brand-green);
  background: var(--brand-green-tint);
}
.ai-ask-row {
  display: flex;
  gap: 8px;
  margin-top: 12px;
}
.ai-suggestions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}
.ai-sug {
  cursor: pointer;
}

/* 对比浮条 */
.compare-bar {
  position: fixed;
  left: 50%;
  bottom: 24px;
  transform: translateX(-50%);
  z-index: 60;
  display: flex;
  align-items: center;
  gap: 12px;
  background: var(--bg-card);
  border: 1px solid var(--border-1);
  box-shadow: var(--shadow-lg);
  border-radius: var(--radius-full);
  padding: 8px 18px;
}
.cb-text {
  font-size: var(--fs-sm);
  color: var(--text-1);
}

.desc-card {
  margin-top: 16px;
}

.desc-title {
  font-weight: 600;
}

.desc-content {
  font-size: var(--fs-base);
  color: var(--text-2);
  line-height: 1.9;
  white-space: pre-line;
}

/* ===== D3 品质溯源 ===== */
.trace-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px 24px;
}
.trace-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.trace-label {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.trace-value {
  font-size: var(--fs-sm);
  color: var(--text-1);
}
.report-img {
  width: 56px;
  height: 56px;
  border-radius: 6px;
  vertical-align: middle;
  cursor: pointer;
}
.report-name {
  margin-left: 10px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.report-pdf-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: var(--radius-xs);
  background: var(--bg-subtle);
  color: var(--brand-green);
  font-weight: 600;
  text-decoration: none;
  border: 1px solid var(--border-1);
  font-size: var(--fs-sm);
}
.report-pdf-link:hover {
  background: var(--brand-green-tint);
}
.pdf-badge {
  display: inline-block;
  padding: 0 6px;
  border-radius: var(--radius-xs);
  background: var(--brand-price);
  color: var(--text-invert);
  font-size: var(--fs-xs);
  font-weight: 700;
  line-height: 1.6;
}
.temp-chart {
  width: 100%;
}
.temp-svg {
  width: 100%;
  height: 140px;
  display: block;
  background: var(--bg-subtle);
  border-radius: var(--radius-sm);
}
.temp-axis {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: var(--fs-xs);
  color: var(--text-3);
  margin-top: 4px;
}
.temp-zone-tag {
  color: var(--brand-green);
}

.review-header {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.review-rate {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.review-body {
  display: flex;
  gap: 24px;
}

.review-summary {
  width: 260px;
  flex-shrink: 0;
  display: flex;
  gap: 16px;
  align-items: center;
}

.review-score {
  text-align: center;
}

.review-score .score {
  display: block;
  font-size: 34px;
  font-weight: 700;
  color: var(--brand-accent-deep);
  line-height: 1.1;
}

.score-label {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.review-dist {
  flex: 1;
}

.dist-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-xs);
  color: var(--text-2);
  line-height: 1.9;
}

.dist-row .el-progress {
  flex: 1;
}

.dist-count {
  width: 28px;
  text-align: right;
  color: var(--text-4);
}

.review-list {
  flex: 1;
  min-width: 0;
}

.review-item {
  padding: 12px 0;
  border-bottom: 1px solid var(--border-1);
}

.review-item:last-child {
  border-bottom: none;
}

.review-user {
  display: flex;
  align-items: center;
  gap: 8px;
}

.review-nickname {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-right: 4px;
}

.review-content {
  font-size: var(--fs-base);
  color: var(--text-1);
  line-height: 1.7;
  margin: 8px 0 6px;
}

.review-time {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.review-reply {
  margin-left: 12px;
  color: var(--brand-green);
}

.review-pagination {
  display: flex;
  justify-content: center;
  margin-top: 12px;
}

.related {
  margin-top: 24px;
}

.section-title {
  font-size: var(--fs-lg);
  font-weight: 700;
  color: var(--text-1);
  margin-bottom: 16px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.related-card {
  cursor: pointer;
  margin-bottom: 16px;
}

.related-image {
  height: 120px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
}

.related-image .emoji {
  font-size: 56px;
}
.related-image .prod-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  border-radius: inherit;
  display: block;
}

.related-name {
  font-size: var(--fs-sm);
  margin: 8px 0 4px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.related-price {
  display: flex;
  align-items: baseline;
  gap: 2px;
}

.related-price .price-symbol {
  font-size: var(--fs-xs);
}

.related-price .price {
  font-size: var(--fs-lg);
}

.unit {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

/* ===== 移动端：图集与信息纵向堆叠，避免 420px 定宽撑破视口 ===== */
@media (max-width: 900px) {
  .detail-layout {
    flex-direction: column;
    gap: 12px;
  }
  .gallery {
    width: 100%;
    padding: 12px;
  }
  .main-image {
    height: auto;
    aspect-ratio: 1 / 1;
    padding: 12px;
  }
  .thumbs {
    margin-top: 10px;
  }
}
@media (max-width: 560px) {
  .breadcrumb {
    font-size: var(--fs-xs);
  }
  .presale-guide {
    padding: 8px 12px;
  }
  /* 窄屏：等级 + 释义占两列会挤，改成单列逐行；时效标题允许换行 */
  .meta-grid {
    grid-template-columns: 1fr;
  }
  .eta-title {
    white-space: normal;
  }
  /* 评价区：260px 定宽的评分分布 + flex 评价列表会横向撑破卡片，
     形成不可聚焦的内部滚动区（axe: scrollable-region-focusable），窄屏改纵向堆叠。 */
  .review-body {
    flex-direction: column;
    gap: 16px;
  }
  .review-summary {
    width: 100%;
    flex-shrink: 1;
  }
}
</style>
