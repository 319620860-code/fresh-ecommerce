/**
 * ESLint 配置（Vue 3 + Vite）。
 * 说明：只对「容易引发 bug」的规则报错，风格类规则交给 Prettier，避免两者打架。
 */
module.exports = {
  root: true,
  env: {
    browser: true,
    es2022: true,
    node: true
  },
  globals: {
    // 构建期常量：vite.config.js 的 define 注入商品图版本号
    __IMAGE_VERSION__: 'readonly'
  },
  extends: ['eslint:recommended', 'plugin:vue/vue3-recommended'],
  parserOptions: {
    ecmaVersion: 'latest',
    sourceType: 'module'
  },
  rules: {
    // 组件名允许单词（views 下大量 Home.vue / Cart.vue 等）
    'vue/multi-word-component-names': 'off',
    // 模板换行 / 属性顺序等风格规则交给 Prettier
    'vue/max-attributes-per-line': 'off',
    'vue/singleline-html-element-content-newline': 'off',
    'vue/multiline-html-element-content-newline': 'off',
    'vue/html-self-closing': 'off',
    'vue/html-indent': 'off',
    // 模板闭合括号的换行由 Prettier 决定（两者会互相打架）
    'vue/html-closing-bracket-newline': 'off',
    'vue/attributes-order': 'off',
    'vue/require-default-prop': 'off',
    'vue/first-attribute-linebreak': 'off',
    'no-unused-vars': ['warn', { args: 'none', ignoreRestSiblings: true }],
    'no-console': 'off',
    // 设计令牌治理：禁止在 JS / 模板表达式中硬编码颜色字面量。
    // 色值唯一来源：① styles/index.css 的 CSS 令牌（var(--token)）；
    // ② utils/brandPalette.js（Canvas / ECharts / Leaflet 等无法消费 CSS 变量的场景）。
    // 例外：utils/brandPalette.js 自身（登记处）与 BrandLogo.vue（品牌标识主资产）已在文件头 eslint-disable。
    'no-restricted-syntax': [
      'error',
      {
        selector: 'Literal[value=/^#([0-9a-fA-F]{3}|[0-9a-fA-F]{4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/]',
        message:
          '禁止硬编码颜色字面量：CSS 场景请使用 var(--token)（styles/index.css），Canvas/ECharts 场景请使用 @/utils/brandPalette'
      },
      {
        // rgba()/hsla() 是 hex 之外的另一条绕过通道（透明度色值同样属于设计令牌治理范围）
        selector: 'Literal[value=/^(rgba?|hsla?)\\(/]',
        message:
          '禁止硬编码 rgba()/hsla() 颜色：请使用 var(--token) 或 @/utils/brandPalette 的语义色（含透明度）常量'
      },
      {
        selector: 'TemplateElement[value.raw=/^(rgba?|hsla?)\\(/]',
        message:
          '禁止在模板字符串中硬编码 rgba()/hsla() 颜色：请使用 var(--token) 或 @/utils/brandPalette 的语义色常量'
      }
    ]
  },
  ignorePatterns: ['dist*/', 'node_modules/', '*.min.js']
}
