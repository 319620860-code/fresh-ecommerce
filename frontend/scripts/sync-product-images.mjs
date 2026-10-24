// 商品图唯一来源：web-preview/products（发布目录自带），构建/开发前同步到 frontend/public/products
import { cpSync, existsSync, rmSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const src = fileURLToPath(new URL('../../web-preview/products', import.meta.url))
const dst = fileURLToPath(new URL('../public/products', import.meta.url))

if (!existsSync(src)) {
  console.error(`[product-images] 缺少源目录：${src}`)
  process.exit(1)
}

rmSync(dst, { recursive: true, force: true })
cpSync(src, dst, { recursive: true })
console.log('[product-images] web-preview/products -> frontend/public/products 已同步')
