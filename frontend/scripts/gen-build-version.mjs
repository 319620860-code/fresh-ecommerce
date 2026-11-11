/**
 * 构建版本号生成（prebuild 第一步）。
 *
 * 每次构建生成一个基于时间戳的短版本号，写入 node_modules/.cache/fresh-image-version.txt，
 * 由 vite.config.js 读取后通过 define 注入 __IMAGE_VERSION__，最终拼到商品图 URL 的 ?v= 上。
 * 作用：商品图文件名没有内容指纹，Cloudflare 边缘对 /products/** 有 24h 强缓存，
 * 换图后只有 URL 变化才能触发边缘回源；版本号随构建变化，正好满足这一点。
 *
 * 版本号不入库、不手写：不执行 prebuild（如直接 vite dev）时 vite.config 会退回进程启动时间。
 */
import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const FILE = resolve(dirname(fileURLToPath(import.meta.url)), '../node_modules/.cache/fresh-image-version.txt')
const version = Date.now().toString(36)

mkdirSync(dirname(FILE), { recursive: true })
writeFileSync(FILE, `${version}\n`)
console.log(`[image-version] ${version}`)
