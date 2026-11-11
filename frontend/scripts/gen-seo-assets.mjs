/**
 * 生成 SEO 静态资产：public/llms.txt
 *
 * - sitemap.xml 不再静态生成：nginx 对根目录静态文件优先，构建产物里的 sitemap.xml
 *   会永远盖住后端 SpaMetaController 的动态版本，新上架商品进不了站点地图；
 *   这里同时清理历史遗留的 public/sitemap.xml，让 /sitemap.xml 回落到后端动态生成。
 * - llms.txt 不依赖后端/数据库，纯静态生成，构建机无网络也能跑。
 *
 * 用法：node scripts/gen-seo-assets.mjs
 */
import { rmSync, writeFileSync, mkdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { CATEGORY_PAGES, COMPLIANCE, isFilled, SITE_DESCRIPTION, SITE_NAME, SITE_URL } from '../src/config/siteInfo.js'
import { PRODUCTS } from './lib/products.mjs'

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')

function abs(path) {
  return `${SITE_URL}${path === '/' ? '/' : path}`
}

function buildLlmsTxt() {
  const categories = CATEGORY_PAGES.map((page) => `- ${page.name}：${abs(page.path)} — ${page.desc}`)
  const products = PRODUCTS.map((product) => `- ${product.name}：${abs(`/product/${product.id}`)}`)
  // 联系方式：只输出已填真值的字段；一条都没有时整段不输出，避免把占位符写进 llms.txt
  const contactLines = []
  if (isFilled(COMPLIANCE.company)) contactLines.push(`- 公司主体：${COMPLIANCE.company}`)
  if (isFilled(COMPLIANCE.licenseNo)) contactLines.push(`- 营业执照：${COMPLIANCE.licenseNo}`)
  if (isFilled(COMPLIANCE.foodLicenseNo)) contactLines.push(`- 食品经营许可证：${COMPLIANCE.foodLicenseNo}`)
  if (isFilled(COMPLIANCE.phone)) contactLines.push(`- 客服电话：${COMPLIANCE.phone}`)
  if (isFilled(COMPLIANCE.address)) contactLines.push(`- 地址：${COMPLIANCE.address}`)
  if (isFilled(COMPLIANCE.icp)) contactLines.push(`- ICP 备案：${COMPLIANCE.icp}`)
  return [
    `# ${SITE_NAME}`,
    '',
    `> ${SITE_DESCRIPTION}`,
    '',
    '站点定位：生鲜电商 · 店仓一体。配送时效按收货地址与商家营业时段实时判定，',
    '半小时达履约保障：承诺时效内送达，超时按规则补偿；覆盖范围具体口径以商品页与结算页展示为准。',
    '',
    `站点首页：${SITE_URL}/`,
    `站点地图：${SITE_URL}/sitemap.xml`,
    `robots：${SITE_URL}/robots.txt`,
    '',
    '## 主要栏目',
    ...categories,
    '',
    '## 商品页',
    ...products,
    ...(contactLines.length ? ['', '## 联系方式', ...contactLines] : []),
    ''
  ].join('\n')
}

mkdirSync(resolve(ROOT, 'public'), { recursive: true })
// 清理历史遗留的静态 sitemap，否则 vite 会继续把它复制进 dist 覆盖后端动态版本
rmSync(resolve(ROOT, 'public/sitemap.xml'), { force: true })
writeFileSync(resolve(ROOT, 'public/llms.txt'), buildLlmsTxt(), 'utf8')
console.log(
  `[seo-assets] llms.txt 已生成（商品 ${PRODUCTS.length} 条）；sitemap.xml 交由后端动态生成，不再产出静态文件`
)
