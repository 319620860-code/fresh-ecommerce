<template>
  <div class="notfound">
    <div class="nf-card">
      <div class="nf-code">404</div>
      <h1 class="nf-title">页面不存在</h1>
      <p class="nf-desc">您访问的页面可能已被移动、删除，或链接有误。</p>
      <div class="nf-actions">
        <el-button type="primary" @click="$router.push('/home')">返回商城</el-button>
        <el-button @click="$router.push('/')">回到首页</el-button>
        <el-button text @click="$router.back()">返回上一页</el-button>
      </div>
    </div>
  </div>
</template>

<script setup>
// 全局兜底：任何未匹配的路由都落在这里，而不是被静默重定向到首页，
// 这样失效入口（如写错的菜单/按钮）对用户可见、可解释。
</script>

<style scoped>
.notfound {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-page, #f5f7f6);
}
.nf-card {
  text-align: center;
  padding: 48px 56px;
  background: var(--bg-card, #fff);
  border-radius: 16px;
  box-shadow: var(--shadow-md);
}
.nf-code {
  font-size: 72px;
  font-weight: 800;
  color: var(--brand-green, #16a34a);
  line-height: 1;
}
.nf-title {
  margin: 12px 0 8px;
  color: var(--text-1, #1f2a24);
}
.nf-desc {
  color: var(--text-3, #6b7785);
  margin: 0 0 24px;
}
.nf-actions {
  display: flex;
  gap: 10px;
  justify-content: center;
}
</style>
