/**
 * 商品图 WebP 转换（可重复执行，原 JPG 保留不删）。
 *
 * 实现：用本机 Chrome 的 canvas.toDataURL('image/webp') 转码，零第三方依赖。
 * 源目录 web-preview/products 是商品图唯一来源（构建前由 sync-product-images 同步到 public），
 * 因此默认先转源目录；若 public/products 已存在也一并补齐。
 *
 * 跳过规则：同名 .webp 已存在且 mtime 不早于 .jpg → 跳过（重复构建几乎零成本）。
 * 找不到 Chrome 时打印警告并以 0 退出，保证 npm run build 不被构建机环境污染打断。
 *
 * 用法：node scripts/convert-products-webp.mjs [--force]
 */
import { existsSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createPage, evaluate, launchChrome } from './lib/chrome.mjs'

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const DIRS = [resolve(ROOT, '../web-preview/products'), resolve(ROOT, 'public/products')]
const FORCE = process.argv.includes('--force')
const QUALITY = 0.82

function listJobs() {
  const jobs = []
  for (const dir of DIRS) {
    if (!existsSync(dir)) continue
    for (const file of readdirSync(dir)) {
      if (!/\.jpe?g$/i.test(file)) continue
      const jpg = join(dir, file)
      const webp = jpg.replace(/\.jpe?g$/i, '.webp')
      if (!FORCE && existsSync(webp) && statSync(webp).mtimeMs >= statSync(jpg).mtimeMs) continue
      jobs.push({ jpg, webp })
    }
  }
  return jobs
}

function kb(bytes) {
  return `${(bytes / 1024).toFixed(1)} KB`
}

async function main() {
  const jobs = listJobs()
  if (!jobs.length) {
    console.log('[webp] 全部商品图已有最新 WebP，跳过')
    return
  }

  const chrome = await launchChrome()
  if (!chrome) {
    console.warn(`[webp] 未找到 Chrome，跳过 ${jobs.length} 张图的 WebP 转换（JPG 兜底仍可用）`)
    return
  }

  const page = await createPage(chrome.port)
  let done = 0
  let before = 0
  let after = 0
  try {
    for (const job of jobs) {
      const b64 = readFileSync(job.jpg).toString('base64')
      const dataUrl = await evaluate(
        page,
        `(async () => {
          const img = new Image();
          img.src = 'data:image/jpeg;base64,${b64}';
          await img.decode();
          const canvas = document.createElement('canvas');
          canvas.width = img.naturalWidth;
          canvas.height = img.naturalHeight;
          canvas.getContext('2d').drawImage(img, 0, 0);
          return canvas.toDataURL('image/webp', ${QUALITY});
        })()`,
        { awaitPromise: true }
      )
      if (!dataUrl || !dataUrl.startsWith('data:image/webp')) {
        throw new Error(`WebP 编码失败: ${job.jpg}`)
      }
      writeFileSync(job.webp, Buffer.from(dataUrl.split(',')[1], 'base64'))
      const jpgSize = statSync(job.jpg).size
      const webpSize = statSync(job.webp).size
      before += jpgSize
      after += webpSize
      done += 1
    }
  } finally {
    page.close()
    chrome.close()
  }

  const saved = before > 0 ? ((1 - after / before) * 100).toFixed(1) : '0'
  console.log(`[webp] 已转换 ${done} 张：JPG ${kb(before)} → WebP ${kb(after)}，体积减少 ${saved}%`)
}

main().catch((err) => {
  console.warn(`[webp] 转换失败（保留 JPG 兜底，不阻断构建）：${err.message}`)
})
