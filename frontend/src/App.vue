<template>
  <el-config-provider :locale="zhCn">
    <router-view />
  </el-config-provider>
</template>

<script setup>
import zhCn from 'element-plus/es/locale/lang/zh-cn'
// 根组件：路由出口。
// ElConfigProvider 提供中文语言包（按需引入模式下替代 app.use(ElementPlus, { locale })），
// 保证 MessageBox 按钮、分页、日期选择器等组件默认文案中文化。
</script>

<style>
/* 全局基础样式（配色与排版变量统一由 styles/index.css 提供） */
* {
  margin: 0;
  padding: 0;
  box-sizing: border-box;
}

html,
body,
#app {
  height: 100%;
}

body {
  font-family: var(--font-sans);
  background-color: var(--bg-page);
  color: var(--text-2);
}

a {
  text-decoration: none;
  color: inherit;
}
</style>
