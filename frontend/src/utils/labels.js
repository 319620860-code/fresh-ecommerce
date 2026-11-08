/**
 * 全站英文枚举 → 中文文案的唯一字典。
 * 页面主文案只允许使用这里的中文；原始编码可放在小号灰字或 tooltip 里辅助排查。
 * 用法：label(ORDER_STATUS, row.status)
 */

/** 通用取值：空值显示 —，未知值保留原值并标注「未识别」，避免静默吞码 */
export function label(map, value) {
  if (value === null || value === undefined || value === '') return '—'
  return map[value] || `${value}（未识别）`
}

/* ==================== 订单 / 交易 ==================== */

export const ORDER_STATUS = {
  CREATED: '待支付',
  PAID: '已支付',
  SHIPPED: '已发货',
  DELIVERED: '已收货',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
  REFUNDING: '退款中',
  REFUNDED: '已退款',
  CLOSED: '已关闭'
}

export const ORDER_TYPE = {
  NORMAL: '普通订单',
  SECKILL: '秒杀订单',
  PRESALE: '预售订单'
}

export const DELIVERY_TYPE = {
  NORMAL: '普通配送',
  COLD_CHAIN: '冷链配送'
}

export const DELIVERY_MODE = {
  STANDARD: '标准配送',
  HALF_HOUR: '半小时达',
  COLD_CHAIN: '冷链配送'
}

export const REFUND_STATUS = {
  NONE: '无退款',
  APPLIED: '退款审核中',
  APPROVED: '已同意退款',
  REJECTED: '已驳回退款',
  REFUNDED: '已退款',
  PARTIAL_REFUNDED: '部分退款'
}

export const PAYMENT_CHANNEL = {
  ALIPAY: '支付宝',
  WECHAT: '微信支付',
  UNIONPAY: '云闪付',
  MOCK: '演示支付',
  CASH: '货到付款'
}

export const PAYMENT_STATUS = {
  PENDING: '待支付',
  SUCCESS: '支付成功',
  PAID: '支付成功',
  FAILED: '支付失败',
  CLOSED: '已关闭',
  REFUNDED: '已退款'
}

export const AFTERSALE_TYPE = {
  QUALITY: '质量问题',
  WEIGHT: '缺斤少两',
  DAMAGE: '破损',
  WRONG: '发错货',
  OTHER: '其他'
}

export const AFTERSALE_STATUS = {
  PENDING: '待处理',
  APPROVED: '已同意',
  REJECTED: '已驳回',
  RESOLVED_REFUND: '已退款解决',
  CLOSED: '已关闭'
}

export const INVOICE_TYPE = {
  COMPANY: '企业',
  PERSONAL: '个人'
}

export const INVOICE_STATUS = {
  APPLIED: '待开票',
  ISSUED: '已开票',
  CANCELLED: '已红冲'
}

export const WITHDRAW_STATUS = {
  APPLIED: '待审核',
  PROCESSING: '转账中',
  PAID: '已打款',
  FAILED: '转账失败',
  REJECTED: '已驳回'
}

export const REFUND_SOURCE = {
  USER: '用户申请',
  PLATFORM: '平台发起',
  MERCHANT: '商家发起'
}

/* ==================== 用户 / 商家 ==================== */

export const ROLE = {
  USER: '用户',
  MERCHANT: '商家',
  ADMIN: '管理员',
  RIDER: '骑手'
}

export const USER_STATUS = {
  1: '正常',
  0: '已禁用',
  ACTIVE: '正常',
  DISABLED: '已禁用'
}

export const MERCHANT_AUDIT_STATUS = {
  PENDING: '待审核',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  NONE: '未提交'
}

export const MERCHANT_STATUS = {
  1: '营业中',
  0: '已停业'
}

export const SUPPLIER_GRADE = {
  A: 'A 级（优质）',
  B: 'B 级（良好）',
  C: 'C 级（观察）',
  N: '暂无评级'
}

/* ==================== 风控 ==================== */

export const RISK_DECISION = {
  PASS: '放行',
  REJECT: '拒绝',
  REVIEW: '待复核'
}

export const RISK_SCENE = {
  SECKILL: '秒杀',
  COUPON_CLAIM: '领券',
  LOGIN: '登录',
  REGISTER: '注册',
  ORDER: '下单',
  PAYMENT: '支付',
  REFUND: '退款'
}

export const RISK_SUBJECT_TYPE = {
  USER: '用户',
  DEVICE: '设备',
  IP: 'IP'
}

/* ==================== 数据质量 ==================== */

export const DATA_QUALITY_STATUS = {
  OPEN: '待处理',
  HANDLED: '已处理',
  IGNORED: '已忽略',
  RESOLVED: '已解决（历史）'
}

export const DATA_QUALITY_SEVERITY = {
  BLOCK: '阻断',
  WARN: '警告',
  INFO: '提示'
}

export const DATA_QUALITY_DOMAIN = {
  PRODUCT: '商品',
  PRICE: '价格',
  STOCK: '库存',
  STORE: '门店',
  ORDER: '订单',
  DELIVERY: '配送',
  COMPETITOR: '竞品'
}

/* ==================== 秒杀对账 ==================== */

export const RECONCILE_GRADE = {
  OK: '账实一致',
  WARN: '轻微差异',
  BLOCK: '严重差异'
}

export const RECONCILE_STATUS = {
  OPEN: '待处理',
  RESOLVED: '已解决',
  HANDLED: '已处理',
  IGNORED: '已忽略',
  MATCHED: '已匹配',
  DIFF: '有差异',
  PENDING: '待对账'
}

export const SECKILL_STATUS = {
  ONGOING: '进行中',
  UPCOMING: '未开始',
  ENDED: '已结束',
  SOLD_OUT: '已售罄'
}

/* ==================== 价格审计 ==================== */

export const PRICE_SOURCE = {
  ADMIN_PRICE_ADJUST: '平台改价',
  MERCHANT_PRODUCT_EDIT: '商家改价',
  PROMOTION_AUTO: '活动自动调价',
  STOCK_ALERT_PROMO: '库存预警促销',
  DYNAMIC_PRICING: '动态定价',
  SECKILL: '秒杀活动',
  BATCH_IMPORT: '批量导入',
  MANUAL: '人工改价'
}

export const PRICE_WARNING = {
  MARGIN_LOW: '毛利率过低',
  DISCOUNT_GT_50: '折扣力度超 50%',
  MARGIN_BELOW_FLOOR: '低于毛利下限'
}

/* ==================== 竞品采集 ==================== */

export const EVIDENCE_LEVEL = {
  L1: 'L1（页面直采）',
  L2: 'L2（接口探测）',
  L3: 'L3（间接推断）'
}

export const CAPTURE_SOURCE = {
  API_PROBE: '接口探测',
  PAGE_SNAPSHOT: '页面快照',
  MANUAL: '人工录入',
  IOT_MOCK: '探针',
  MQTT: 'IoT 网关'
}

/* ==================== 运力风险 ==================== */

export const CAPACITY_RISK_REASON = {
  PLATFORM_UNAVAILABLE: '平台暂不可用',
  NO_RIDER: '无可用骑手',
  OVERLOAD: '骑手超载',
  TIMEOUT: '派单超时'
}

/* ==================== 履约 / 售后工单 ==================== */

export const SLA_ALERT_STATUS = {
  PENDING: '待处理',
  URGED: '已催单',
  HANDLED: '已处理',
  RESOLVED: '已解决'
}

export const PLATFORM_TICKET_STATUS = {
  PENDING: '待处理',
  PROCESSING: '处理中',
  RESOLVED_REFUND: '已退款解决',
  RESOLVED: '已解决',
  REJECTED: '已驳回'
}

/* ==================== 库存预警 ==================== */

export const STOCK_ALERT_TYPE = {
  LOW_STOCK: '低库存',
  EXPIRING: '临期',
  EXPIRING_URGENT: '临期紧急（24 小时内）'
}

export const STOCK_ALERT_STATUS = {
  PENDING: '待处理',
  HANDLED: '已处理',
  IGNORED: '已忽略'
}

export const STOCK_ALERT_ACTION = {
  RESTOCK: '补货',
  ADJUST_THRESHOLD: '调整预警阈值',
  OFF_SHELF: '下架',
  EXPIRING_PROMO: '临期促销',
  PROMOTION: '促销'
}

/* ==================== 卡密 / 优惠券 / 采购 ==================== */

export const CARD_KEY_STATUS = {
  UNUSED: '未兑换',
  USED: '已兑换',
  REVOKED: '已作废',
  EXPIRED: '已过期'
}

export const COUPON_USER_STATUS = {
  UNUSED: '未使用',
  USED: '已使用',
  EXPIRED: '已过期'
}

export const COUPON_TYPE = {
  FULL_REDUCTION: '满减券',
  DISCOUNT: '折扣券'
}

export const PURCHASE_STATUS = {
  PENDING: '待入库',
  RECEIVED: '已入库',
  CANCELLED: '已取消'
}

/* ==================== 通知 / 业务流水 ==================== */

export const NOTIFY_TYPE = {
  ORDER: '订单通知',
  COUPON: '优惠券',
  SLA_ALERT: '履约告警',
  STOCK: '库存预警',
  SUPPLIER: '供应商资质',
  SYSTEM: '系统通知'
}

export const STOCK_BIZ_TYPE = {
  ORDER_RESERVE: '下单预占',
  ORDER_CANCEL: '取消回补',
  PURCHASE_IN: '采购入库',
  MANUAL: '后台调整',
  DAMAGE: '损耗出库',
  EXPIRE: '过期报废',
  REFUND_PARTIAL: '部分退款回补'
}
