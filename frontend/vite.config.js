import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'
import { fileURLToPath, URL } from 'node:url'
import { existsSync, readFileSync } from 'node:fs'

// 商品图版本号：prebuild 的 gen-build-version.mjs 写入，构建时注进 __IMAGE_VERSION__。
// 未走 prebuild（直接 vite / vite preview）时退回进程启动时间，保证 dev 下也有可用值。
const VERSION_FILE = fileURLToPath(new URL('./node_modules/.cache/fresh-image-version.txt', import.meta.url))
const imageVersion =
  (existsSync(VERSION_FILE) && readFileSync(VERSION_FILE, 'utf8').trim()) || Date.now().toString(36)

// Vite 配置：开发端口 5173，/api 代理到后端 8081（与超市系统 8080 隔离）
export default defineConfig({
  // 商品图 URL 统一由 utils/productImage.js 的 withImageVersion() 拼 ?v=，此处只负责注入版本常量
  define: {
    __IMAGE_VERSION__: JSON.stringify(imageVersion)
  },
  plugins: [
    vue(),
    // Element Plus 组件按需引入（维度6）：模板中的 <el-xxx> 与 v-loading 指令自动按需注册，
    // 未使用的组件不进入产物，显著减小首屏 JS。
    // importStyle: 'css' —— 每个组件/指令附带自身 theme-chalk 样式，不再全量引入 dist/index.css；
    // 函数式 API（ElMessage / ElMessageBox）不经过模板解析，样式在 main.js 单独引入。
    Components({
      resolvers: [ElementPlusResolver({ importStyle: 'css' })],
      dts: false
    })
  ],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  build: {
    rollupOptions: {
      output: {
        // 包体拆分：echarts 独立异步 chunk（非图表页首屏不加载）；
        // 图标全量注册体积大且稳定，独立 chunk 利于长缓存。
        // 注意：不再把 element-plus 整包固定进 vendor，否则按需引入的 tree-shaking 会失效。
        manualChunks: {
          echarts: ['echarts/core', 'echarts/charts', 'echarts/components', 'echarts/features', 'echarts/renderers'],
          icons: ['@element-plus/icons-vue'],
          vue: ['vue', 'vue-router', 'pinia']
        }
      }
    }
  },
  server: {
    port: 5173,
    host: '0.0.0.0',
    allowedHosts: true,
    proxy: {
      '/api': {
        // 用 127.0.0.1 显式走 IPv4：Node 18+ 会把 localhost 解析到 ::1，
        // 后端仅监听 IPv4 时代理会报 upstream connect failed (502)
        target: 'http://127.0.0.1:8081',
        changeOrigin: true
      },
      // 上传文件由 Java 后端静态映射提供（/products/**、/evidence/**），
      // <img src> 不会带 Authorization，需同源代理 + 后端 Cookie 鉴权。
      // 注意：只代理「图片文件」，不能整段代理 /products —— 否则前端 /products 路由会被后端同名目录截走。
      '^/products/.+\\.(?:jpe?g|png|webp|avif|gif|svg)$': {
        target: 'http://127.0.0.1:8081',
        changeOrigin: true
      },
      '/evidence': { target: 'http://127.0.0.1:8081', changeOrigin: true }
    }
  }
})
