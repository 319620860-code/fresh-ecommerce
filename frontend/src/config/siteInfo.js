/**
 * 站点事实与合规占位常量（唯一来源）。
 *
 * 这里集中放「对外口径」：品牌名、标题后缀、公开基址、结构化数据用的 logo，
 * 以及页脚/JSON-LD/llms.txt 共用的备案与联系方式占位。
 * 运营方拿到真实主体信息后，只改这一个文件即可全站生效。
 */

/** 品牌名 */
export const SITE_NAME = '鲜达生鲜'

/** 站点完整标题：品牌 + 半小时达主线卖点 + 品牌表述 */
export const SITE_TITLE_SUFFIX = '鲜达生鲜 - 半小时达 · 产地直采 · 冷链直达 · 新鲜不隔夜'

/** 公开站点基址（结构化数据与绝对链接使用） */
export const SITE_URL = 'https://xianda.me'

/** 结构化数据 logo（绝对地址，便于抓取） */
export const SITE_LOGO = `${SITE_URL}/favicon.svg`

/** 首页 description：保留半小时达主线卖点，用履约机制表述代替「最快」绝对化说法 */
export const SITE_DESCRIPTION =
  '鲜达生鲜 B2C 电商平台：时令果蔬、肉禽蛋品、海鲜水产产地直采，全程冷链配送，新鲜度分级，临期折扣提醒；半小时达履约保障：承诺时效内送达，超时按规则补偿，运力不足提前预警。'

/** 占位符形态：`[COMPANY]` 这类全大写方括号串 */
const PLACEHOLDER_PATTERN = /^\[[A-Z0-9_]+\]$/

/**
 * 是否已填真值：空串、纯空白、`[PLACEHOLDER]` 一律视为未填。
 * 页脚、JSON-LD、llms.txt、商品页履约细则统一用它决定是否渲染，
 * 以后把 COMPLIANCE / DELIVERY_POLICY 里的占位换成真值，页面会自动出现，不用改模板。
 */
export function isFilled(value) {
  const text = String(value ?? '').trim()
  return text !== '' && !PLACEHOLDER_PATTERN.test(text)
}

/**
 * 合规与联系信息占位：上线前替换为真实值；留占位则不渲染。
 * 页脚、JSON-LD、llms.txt 全部引用这里，避免多处漂移。
 */
export const COMPLIANCE = {
  company: '[COMPANY]',
  licenseNo: '[LICENSE_NO]',
  foodLicenseNo: '[FOOD_LICENSE_NO]',
  phone: '[PHONE]',
  address: '[ADDRESS]',
  icp: '[ICP]'
}

/**
 * 半小时达履约细则占位：商品页配送模块展示，真值待运营确认后替换。
 * 补偿金额、预警阈值一类没有真值的先放占位，避免把编造数字当承诺发出去。
 */
export const DELIVERY_POLICY = {
  /** 超时补偿规则（现行 D4 承诺分层：退配送费 / 免运费单发 SLAFF- 券 / 硬超时追加无门槛券） */
  compensationRule:
    '退配送费 / 免运费单发 SLAFF- 券 / 硬超时追加 5 元无门槛券，30 天有效，门槛 49 元',
  /** 运力不足提前预警的触发条件（暂无明确规则，保留占位即不渲染） */
  alertThreshold: '[ALERT_THRESHOLD]',
  /** 配送时段口径：这是现行业务规则，可直接展示 */
  slotPolicy: '配送时段以结算页可选时段为准；门店打烊后下单顺延至下一营业时段。'
}

/** 栏目页清单：sitemap / llms.txt / 预渲染共用 */
export const CATEGORY_PAGES = [
  { path: '/', name: '首页', desc: '今日推荐、新鲜度分级与活动会场' },
  { path: '/products', name: '全部商品', desc: '时令果蔬、肉禽蛋品、海鲜水产分类浏览' },
  { path: '/promotion', name: '活动', desc: '限时秒杀与产地预售场次' },
  { path: '/solar-term', name: '节气秒杀专场', desc: '当季时令商品专场' },
  { path: '/blind-box', name: '惜食盲盒', desc: '临期批次打包低价，减少到期报废' },
  { path: '/brand-hall', name: '品牌馆', desc: '认证入驻商家与店铺品牌故事' },
  { path: '/scan', name: '扫码购', desc: '按包装条码直达商品' }
]
