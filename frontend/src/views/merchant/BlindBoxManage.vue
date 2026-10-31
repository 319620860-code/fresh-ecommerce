<template>
  <div class="bb-manage">
    <div class="bb-head" :class="{ 'bb-head-compact': embedded }">
      <h2 v-if="!embedded">惜食盲盒</h2>
      <el-button type="primary" @click="openCreate">新建盲盒</el-button>
    </div>
    <div v-if="!embedded" class="bb-tip">
      把临期好物打包成固定低价盲盒出售：消费者购买前看不到内容，下单后揭晓——比逐件打折更容易消化临期组合，
      也是损耗治理闭环的商家侧入口。
    </div>

    <div v-loading="loading" class="bb-list">
      <div v-for="b in boxes" :key="b.id" class="bb-card">
        <div class="bb-cover">
          <LazyImg :src="b.coverImage" class="bb-img" alt="" />
        </div>
        <div class="bb-info">
          <div class="bb-title">
            {{ b.title }}
            <el-tag size="small" :type="b.status === 1 ? 'success' : 'info'" effect="plain" round>{{
              b.status === 1 ? '在售' : '已下架'
            }}</el-tag>
          </div>
          <div class="bb-meta">
            <span class="bb-price">¥{{ format(b.price) }}</span>
            <span class="bb-origin">原价 ¥{{ format(b.originalTotal) }}</span>
            <span>立省 {{ b.savePercent }}%</span>
            <span>库存 {{ b.stock }} 份</span>
          </div>
          <div class="bb-items">
            <el-tag v-for="it in b.items" :key="it.productId" size="small" effect="plain" round>
              {{ it.productName }} × {{ it.quantity }}
            </el-tag>
          </div>
        </div>
        <div class="bb-ops">
          <el-button size="small" @click="toggle(b)">
            {{ b.status === 1 ? '下架' : '上架' }}
          </el-button>
        </div>
      </div>
      <el-empty v-if="!loading && !boxes.length" description="还没有盲盒，点右上角新建一个" />
    </div>

    <el-dialog v-model="createVisible" title="新建惜食盲盒" width="560px">
      <el-form label-width="90px">
        <el-form-item label="盲盒名称" required>
          <el-input v-model="form.title" maxlength="60" show-word-limit placeholder="如：临期蔬菜惜食盒" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item label="盲盒价" required>
          <el-input-number v-model="form.price" :min="0.01" :precision="2" :step="1" />
        </el-form-item>
        <el-form-item label="可售份数" required>
          <el-input-number v-model="form.stock" :min="1" :max="999" />
        </el-form-item>
        <el-form-item label="内含商品" required>
          <div class="bb-item-rows">
            <div v-for="(row, i) in form.items" :key="i" class="bb-item-row">
              <el-select v-model="row.productId" filterable placeholder="选择商品" class="bb-product-select">
                <el-option
                  v-for="p in products"
                  :key="p.id"
                  :label="`${p.name}（¥${format(p.price)}）`"
                  :value="p.id"
                />
              </el-select>
              <el-input-number v-model="row.quantity" :min="1" :max="5" size="small" />
              <el-button text type="danger" @click="form.items.splice(i, 1)">删除</el-button>
            </div>
            <el-button size="small" text type="primary" @click="addItem">+ 添加商品</el-button>
          </div>
        </el-form-item>
        <el-form-item label="原价合计">
          <b>¥{{ format(originalTotal) }}</b>
          <span class="bb-calc-tip">（盲盒价需低于该值，当前让利 {{ savePercent }}%）</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  merchantBlindBoxes,
  merchantBlindBoxCreate,
  merchantBlindBoxStatus
} from '@/api/blindBox'
import { merchantProducts } from '@/api/merchant'
import LazyImg from '@/components/LazyImg.vue'

// embedded：作为「我的活动」里的活动类型页签复用，只隐掉页面级标题与说明，
// 新建盲盒、改内容、上下架等操作入口全部保留
const props = defineProps({ embedded: { type: Boolean, default: false } })
const embedded = computed(() => props.embedded)

const loading = ref(true)
const boxes = ref([])
const products = ref([])
const createVisible = ref(false)
const saving = ref(false)
const form = reactive({ title: '', description: '', price: 19.9, stock: 10, items: [] })

function format(v) {
  return v == null ? '0.00' : Number(v).toFixed(2)
}

const originalTotal = computed(() =>
  form.items.reduce((s, row) => {
    const p = products.value.find((x) => x.id === row.productId)
    return s + (p ? Number(p.price) * (row.quantity || 1) : 0)
  }, 0)
)
const savePercent = computed(() => {
  if (!(originalTotal.value > 0)) return 0
  return Math.max(0, Math.round((1 - Number(form.price || 0) / originalTotal.value) * 100))
})

async function load() {
  loading.value = true
  try {
    const res = await merchantBlindBoxes()
    boxes.value = res.data || []
  } catch (e) {
    boxes.value = []
  } finally {
    loading.value = false
  }
}

async function loadProducts() {
  try {
    const res = await merchantProducts({ page: 1, size: 100 })
    const d = res.data || {}
    products.value = d.records || d.list || []
  } catch (e) {
    products.value = []
  }
}

function openCreate() {
  form.title = ''
  form.description = ''
  form.price = 19.9
  form.stock = 10
  form.items = [{ productId: null, quantity: 1 }]
  createVisible.value = true
}

function addItem() {
  if (form.items.length >= 6) {
    ElMessage.warning('盲盒最多装 6 件商品')
    return
  }
  form.items.push({ productId: null, quantity: 1 })
}

async function submit() {
  if (!form.title.trim()) {
    ElMessage.warning('请填写盲盒名称')
    return
  }
  const items = form.items.filter((x) => x.productId)
  if (!items.length) {
    ElMessage.warning('请选择盲盒内商品')
    return
  }
  saving.value = true
  try {
    await merchantBlindBoxCreate({
      title: form.title.trim(),
      description: form.description,
      price: form.price,
      stock: form.stock,
      items
    })
    ElMessage.success('盲盒已创建')
    createVisible.value = false
    await load()
  } catch (e) {
    // 请求层已提示
  } finally {
    saving.value = false
  }
}

async function toggle(b) {
  try {
    await merchantBlindBoxStatus(b.id, b.status === 1 ? 0 : 1)
    await load()
  } catch (e) {
    // 请求层已提示
  }
}

onMounted(async () => {
  await Promise.all([load(), loadProducts()])
})
</script>

<style scoped>
.bb-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.bb-head h2 {
  margin: 0;
  font-size: 18px;
}
.bb-head-compact {
  justify-content: flex-end;
  margin: 14px 0 10px;
}
.bb-tip {
  font-size: 12px;
  color: var(--text-2);
  line-height: 1.7;
  margin-bottom: 14px;
}
.bb-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 100px;
}
.bb-card {
  display: flex;
  gap: 14px;
  border: 1px solid var(--border-1);
  border-radius: 10px;
  padding: 12px;
  align-items: center;
}
.bb-cover {
  width: 96px;
  height: 96px;
  border-radius: 8px;
  overflow: hidden;
  flex-shrink: 0;
  background: var(--surface-2, #f5f7fa);
}
.bb-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.bb-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.bb-title {
  font-size: 15px;
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 8px;
}
.bb-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--text-2);
}
.bb-price {
  font-size: 16px;
  font-weight: 700;
  color: var(--brand-price);
}
.bb-origin {
  text-decoration: line-through;
  color: var(--text-3);
}
.bb-items {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.bb-ops {
  flex-shrink: 0;
}
.bb-item-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.bb-item-row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.bb-product-select {
  flex: 1;
}
.bb-calc-tip {
  font-size: 12px;
  color: var(--text-3);
  margin-left: 8px;
}
</style>
