/**
 * 极简 JSON-LD 注入器（无第三方依赖）。
 *
 * 约定：
 *  - 每个页面用固定 id 注册一块 <script type="application/ld+json">；
 *  - 路由切换/组件卸载时按 id 移除，避免残留上一页的结构化数据；
 *  - 注入前先删同 id 旧节点，保证预渲染 HTML 与客户端接管后只有一份。
 */
import { isFilled, SITE_LOGO, SITE_NAME, SITE_URL } from '@/config/siteInfo'

const ID_PREFIX = 'seo-jsonld-'

function elementId(id) {
  return `${ID_PREFIX}${id}`
}

/** 写一块 JSON-LD；data 为 null/undefined 时仅清理旧节点 */
export function applyJsonLd(id, data) {
  const domId = elementId(id)
  document.getElementById(domId)?.remove()
  if (!data) return
  const script = document.createElement('script')
  script.type = 'application/ld+json'
  script.id = domId
  script.setAttribute('data-seo-jsonld', '')
  // 商品名/描述可能含 </script>，转义 < 防止提前闭合脚本标签
  script.textContent = JSON.stringify(data).replace(/</g, '\\u003c')
  document.head.appendChild(script)
}

export function removeJsonLd(id) {
  document.getElementById(elementId(id))?.remove()
}

/** 相对路径转绝对地址：结构化数据里的 image/url 必须是绝对地址 */
export function absoluteUrl(path) {
  if (!path) return ''
  try {
    return new URL(path, SITE_URL).href
  } catch {
    return path
  }
}

/** Organization 节点：品牌主体 */
export function organizationNode() {
  return {
    '@type': 'Organization',
    '@id': `${SITE_URL}/#organization`,
    name: SITE_NAME,
    url: SITE_URL,
    logo: SITE_LOGO
  }
}

/** Store 节点：线下店仓一体门店；地址/电话没填真值就不输出，避免结构化数据里出现方括号占位 */
export function storeNode({ address, telephone } = {}) {
  const node = {
    '@type': 'Store',
    '@id': `${SITE_URL}/#store`,
    name: SITE_NAME,
    url: SITE_URL,
    image: SITE_LOGO
  }
  if (isFilled(address)) {
    node.address = { '@type': 'PostalAddress', streetAddress: String(address).trim() }
  }
  if (isFilled(telephone)) {
    node.telephone = String(telephone).trim()
  }
  return node
}

/** BreadcrumbList：items = [{ name, path }] */
export function breadcrumbNode(items) {
  return {
    '@type': 'BreadcrumbList',
    itemListElement: items.map((item, index) => ({
      '@type': 'ListItem',
      position: index + 1,
      name: item.name,
      item: absoluteUrl(item.path)
    }))
  }
}
