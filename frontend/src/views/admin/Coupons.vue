<template>
  <div class="admin-coupons">
    <header class="page-head">
      <div>
        <p>创建全场券、会员专属券或定向券。定向券（指定分类/商品）的优惠仅按适用商品小计计算，不会带全单打折；专属券仅对应等级及以上的用户可领取。</p>
      </div>
      <el-button type="primary" @click="openCreate">新建优惠券</el-button>
    </header>

    <el-card shadow="never" v-loading="loading">
      <el-table :data="list" size="default" empty-text="暂无优惠券：可切换状态筛选，或点「新建优惠券」创建">
        <el-table-column prop="name" label="券名称" min-width="170" show-overflow-tooltip />
        <el-table-column label="面额 / 折扣" width="110">
          <template #default="{ row }">
            <span v-if="row.type === 'DISCOUNT'">{{ (row.discountRate * 10).toFixed(1) }} 折</span>
            <span v-else>¥{{ row.amount }}</span>
          </template>
        </el-table-column>
        <el-table-column label="使用门槛" width="90">
          <template #default="{ row }">{{ row.threshold > 0 ? `满${row.threshold}` : '无门槛' }}</template>
        </el-table-column>
        <el-table-column label="适用范围" width="150">
          <template #default="{ row }">
            <el-tag v-if="row.scope === 'CATEGORY'" type="warning" size="small" effect="plain">限指定分类</el-tag>
            <el-tag v-else-if="row.scope === 'PRODUCT'" type="danger" size="small" effect="plain">限指定商品</el-tag>
            <el-tag v-else type="info" size="small" effect="plain">全场可用</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="适用会员" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.memberLevelId >= 3" type="warning" size="small">金卡及以上</el-tag>
            <el-tag v-else-if="row.memberLevelId === 2" size="small">银卡及以上</el-tag>
            <el-tag v-else type="info" size="small">全部用户</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="领取 / 库存" width="100">
          <template #default="{ row }">{{ row.claimedCount }} / {{ row.totalCount }}</template>
        </el-table-column>
        <el-table-column prop="perLimit" label="每人限领" width="80" />
        <el-table-column prop="validDays" label="有效期" width="80">
          <template #default="{ row }">{{ row.validDays }} 天</template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small">
              {{ row.status === 1 ? '进行中' : '已下架' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 新建券弹窗 -->
    <el-dialog v-model="dialogVisible" title="新建优惠券" width="520px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <el-form-item label="券名称" prop="name">
          <el-input v-model="form.name" maxlength="30" show-word-limit placeholder="如：夏日冰饮 满49减10" />
        </el-form-item>
        <el-form-item label="券类型">
          <el-radio-group v-model="form.type">
            <el-radio value="FULL_REDUCTION">满减券</el-radio>
            <el-radio value="DISCOUNT">折扣券</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.type === 'FULL_REDUCTION'" label="使用门槛" prop="threshold">
          <el-input-number v-model="form.threshold" :min="0" :max="9999" :precision="0" />
          <span class="form-tip">0 = 无门槛；定向券按<b>适用商品</b>小计判断</span>
        </el-form-item>
        <el-form-item v-if="form.type === 'FULL_REDUCTION'" label="券面额" prop="amount">
          <el-input-number v-model="form.amount" :min="0.5" :max="999" :precision="2" />
          <span class="form-tip">元（不能超过门槛）</span>
        </el-form-item>
        <template v-if="form.type === 'DISCOUNT'">
          <el-form-item label="折扣率">
            <el-input-number v-model="form.discountRate" :min="0.5" :max="0.99" :step="0.05" :precision="2" />
            <span class="form-tip">0.90 = 9 折；仅对<b>适用商品</b>小计打折</span>
          </el-form-item>
          <el-form-item label="最高优惠">
            <el-input-number v-model="form.discountCap" :min="1" :max="999" :precision="0" />
            <span class="form-tip">单笔最多优惠金额（元）</span>
          </el-form-item>
        </template>
        <el-form-item label="适用范围">
          <el-radio-group v-model="form.scope">
            <el-radio value="ALL">全场可用</el-radio>
            <el-radio value="CATEGORY">指定分类</el-radio>
            <el-radio value="PRODUCT">指定商品</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.scope === 'CATEGORY'" label="适用分类" prop="scopeIds">
          <el-select
            v-model="form.scopeIds"
            multiple
            filterable
            clearable
            placeholder="选择适用的商品分类"
            style="width: 100%"
          >
            <el-option v-for="c in flatCategories" :key="c.id" :label="c.label" :value="String(c.id)" />
          </el-select>
        </el-form-item>
        <el-form-item v-else-if="form.scope === 'PRODUCT'" label="适用商品" prop="scopeIds">
          <div class="product-picker">
            <el-select
              v-model="form.scopeIds"
              multiple
              filterable
              remote
              clearable
              reserve-keyword
              :remote-method="searchProducts"
              :loading="productSearching"
              placeholder="搜索商品名称 / 编号"
              style="width: 100%"
            >
              <el-option v-for="p in productOptions" :key="p.id" :label="p.name" :value="String(p.id)" />
            </el-select>
          </div>
          <span class="form-tip">仅所选商品参与门槛与折扣计算</span>
        </el-form-item>
        <el-form-item label="适用会员">
          <el-select v-model="form.memberLevelId" style="width: 100%">
            <el-option label="全部用户可领" :value="0" />
            <el-option label="银卡及以上专属" :value="2" />
            <el-option label="金卡及以上专属" :value="3" />
          </el-select>
        </el-form-item>
        <el-form-item label="每人限领">
          <el-input-number v-model="form.perLimit" :min="1" :max="10" :precision="0" />
        </el-form-item>
        <el-form-item label="发放总量">
          <el-input-number v-model="form.totalCount" :min="1" :max="99999" :precision="0" />
        </el-form-item>
        <el-form-item label="有效期">
          <el-input-number v-model="form.validDays" :min="1" :max="365" :precision="0" />
          <span class="form-tip">领取后 {{ form.validDays }} 天内有效</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">发放</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminCouponList, adminCouponCreate } from '@/api/admin'
import { categoryTree } from '@/api/category'
import { productList } from '@/api/product'

const list = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const formRef = ref(null)

const form = reactive({
  name: '',
  type: 'FULL_REDUCTION',
  threshold: 30,
  amount: 5,
  discountRate: 0.9,
  discountCap: 30,
  scope: 'ALL',
  scopeIds: [],
  memberLevelId: 0,
  perLimit: 1,
  totalCount: 1000,
  validDays: 30
})

const rules = {
  name: [{ required: true, message: '请填写券名称', trigger: 'blur' }],
  scopeIds: [
    {
      validator: (rule, value, callback) => {
        if (form.scope !== 'ALL' && (!value || !value.length)) {
          callback(form.scope === 'CATEGORY' ? '请选择适用的商品分类' : '请选择适用的商品')
        } else {
          callback()
        }
      },
      trigger: 'change'
    }
  ]
}

const categories = ref([])
const flatCategories = computed(() => {
  const out = []
  const walk = (nodes, depth) => {
    const list = nodes || []
    list.forEach((n) => {
      out.push({ id: n.id, label: `${'　'.repeat(depth)}${n.name}` })
      if (n.children && n.children.length) walk(n.children, depth + 1)
    })
  }
  walk(categories.value, 0)
  return out
})

const productOptions = ref([])
const productSearching = ref(false)

async function searchProducts(keyword) {
  productSearching.value = true
  try {
    const res = await productList({ keyword: keyword || '', page: 1, size: 20 })
    productOptions.value = (res.data && res.data.records) || []
  } catch (e) {
    console.warn('[admin/Coupons] 商品搜索失败', e)
    productOptions.value = []
  } finally {
    productSearching.value = false
  }
}

async function load() {
  loading.value = true
  try {
    const res = await adminCouponList()
    list.value = res.data || []
  } catch (e) {
    console.warn('[admin/Coupons] 优惠券列表加载失败', e)
    list.value = []
  } finally {
    loading.value = false
  }
}

function openCreate() {
  Object.assign(form, {
    name: '', type: 'FULL_REDUCTION', threshold: 30, amount: 5,
    discountRate: 0.9, discountCap: 30, scope: 'ALL', scopeIds: [],
    memberLevelId: 0, perLimit: 1, totalCount: 1000, validDays: 30
  })
  productOptions.value = []
  dialogVisible.value = true
}

async function onSave() {
  if (formRef.value) { try { await formRef.value.validate() } catch { return } }
  saving.value = true
  try {
    const payload = {
      ...form,
      scopeIds: form.scope === 'ALL' ? undefined : (form.scopeIds || []).join(',')
    }
    await adminCouponCreate(payload)
    ElMessage.success('优惠券已发放')
    dialogVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await load()
  try {
    const res = await categoryTree()
    categories.value = res.data || []
  } catch {
    /* 分类加载失败不阻塞页面，仅影响定向券范围选择 */
  }
})
</script>

<style scoped>
.admin-coupons {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
  font-size: var(--fs-xl);
}
.page-head p {
  margin: 0;
  font-size: var(--fs-sm);
  color: var(--text-3);
}
.form-tip {
  margin-left: 10px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}
.product-picker {
  width: 100%;
}
</style>
