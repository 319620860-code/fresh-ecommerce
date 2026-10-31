<template>
  <div class="admin-zones">
    <header class="page-head">
      <p class="page-desc">
        这里决定「哪些城市/区县能下单、能不能送冷链、运费与起送价」。下单时按收货地址的城市 + 区县命中区域，
        命中不到会直接拒绝下单。区域名称里请把覆盖的区县逐个写出来（如：成都市近郊（双流/温江/郫都）），
        冷链判定就是按名称里的区县匹配的。
      </p>
      <el-button type="primary" @click="openCreate">新增区域</el-button>
    </header>

    <div class="zones-grid">
      <el-card shadow="never" v-loading="loading" class="zones-card">
        <el-table :data="zones" size="default">
          <el-table-column prop="city" label="城市" width="90" />
          <el-table-column prop="zoneName" label="区域名称（含覆盖区县）" min-width="200" show-overflow-tooltip />
          <el-table-column label="冷链" width="70">
            <template #default="{ row }">
              <el-tag size="small" :type="row.coldChainSupported === 1 ? 'success' : 'info'" effect="plain">
                {{ row.coldChainSupported === 1 ? '支持' : '不支持' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="半小时达" width="80">
            <template #default="{ row }">
              <el-tag size="small" :type="row.halfHourSupported === 1 ? 'success' : 'info'" effect="plain">
                {{ row.halfHourSupported === 1 ? '支持' : '不支持' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="配送费" width="90">
            <template #default="{ row }">¥{{ Number(row.deliveryFee || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="起送价" width="90">
            <template #default="{ row }">¥{{ Number(row.minOrderAmount || 0).toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="130" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text @click="openEdit(row)">编辑</el-button>
              <el-button size="small" text type="danger" @click="remove(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" class="check-card">
        <div class="check-head">
          <div>
            <h3>覆盖检查</h3>
            <p>填一个收货城市与区县，立刻看当前配置判成什么（新建或改完区域后自检用）。</p>
          </div>
        </div>
        <div class="check-row">
          <el-input v-model="check.city" placeholder="城市，如：成都市" />
          <el-input v-model="check.district" placeholder="区/县，如：武侯区" />
          <el-button :loading="checking" @click="runCheck">检查</el-button>
          <span v-if="checkResult" class="check-result" :class="checkResult.covered ? 'is-ok' : 'is-no'">
            {{ checkResult.covered ? '可下单（冷链支持）' : '不可冷链下单' }}：{{
              checkResult.zoneName || checkResult.reason
            }}
          </span>
          <span v-if="checkResult && checkResult.matches && checkResult.matches.length > 1" class="check-warn">
            命中 {{ checkResult.matches.length }} 条区域（{{ checkResult.matches.join('、') }}），按列表顺序取第一条，请清理重叠
          </span>
        </div>
      </el-card>
    </div>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑配送区域' : '新增配送区域'" width="520px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <el-form-item label="城市" prop="city">
          <el-input v-model="form.city" placeholder="如：成都" maxlength="10" />
        </el-form-item>
        <el-form-item label="区域名称" prop="zoneName">
          <el-input v-model="form.zoneName" placeholder="如：成都市近郊（双流/温江/郫都）" maxlength="40" />
          <div class="form-hint">覆盖的区县请逐个写在名称里，冷链与配送半径都按名称里的区县匹配</div>
        </el-form-item>
        <el-form-item label="冷链配送">
          <el-switch v-model="form.coldChainSupported" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="半小时达">
          <el-switch v-model="form.halfHourSupported" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="配送费" prop="deliveryFee">
          <el-input-number v-model="form.deliveryFee" :min="0" :precision="2" :step="1" />
        </el-form-item>
        <el-form-item label="起送价" prop="minOrderAmount">
          <el-input-number v-model="form.minOrderAmount" :min="0" :precision="2" :step="1" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  adminZoneList,
  adminZoneCreate,
  adminZoneUpdate,
  adminZoneRemove,
  adminZoneCheck
} from '@/api/admin'

const loading = ref(false)
const saving = ref(false)
const zones = ref([])
const dialogVisible = ref(false)
const editingId = ref(null)
const formRef = ref(null)
const form = reactive({
  city: '',
  zoneName: '',
  coldChainSupported: 0,
  halfHourSupported: 0,
  deliveryFee: 0,
  minOrderAmount: 0
})
const rules = {
  city: [{ required: true, message: '请填写城市', trigger: 'blur' }],
  zoneName: [{ required: true, message: '请填写区域名称', trigger: 'blur' }],
  deliveryFee: [{ required: true, message: '请填写配送费', trigger: 'blur' }],
  minOrderAmount: [{ required: true, message: '请填写起送价', trigger: 'blur' }]
}

const check = reactive({ city: '', district: '' })
const checking = ref(false)
const checkResult = ref(null)

async function load() {
  loading.value = true
  try {
    const res = await adminZoneList()
    zones.value = res.data || []
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    city: '',
    zoneName: '',
    coldChainSupported: 0,
    halfHourSupported: 0,
    deliveryFee: 0,
    minOrderAmount: 0
  })
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, {
    city: row.city,
    zoneName: row.zoneName,
    coldChainSupported: Number(row.coldChainSupported) === 1 ? 1 : 0,
    halfHourSupported: Number(row.halfHourSupported) === 1 ? 1 : 0,
    deliveryFee: Number(row.deliveryFee || 0),
    minOrderAmount: Number(row.minOrderAmount || 0)
  })
  dialogVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  await formRef.value.validate()
  saving.value = true
  try {
    const payload = { ...form }
    if (editingId.value) await adminZoneUpdate(editingId.value, payload)
    else await adminZoneCreate(payload)
    ElMessage.success('已保存')
    dialogVisible.value = false
    await load()
    if (check.city && check.district) await runCheck()
  } finally {
    saving.value = false
  }
}

async function remove(row) {
  await ElMessageBox.confirm(
    `确认删除「${row.zoneName}」？删除后该城市/区县的顾客将无法下单（冷链判定也会失效）。`,
    '删除配送区域',
    { type: 'warning' }
  )
  await adminZoneRemove(row.id)
  ElMessage.success('已删除')
  await load()
}

async function runCheck() {
  if (!check.city.trim() || !check.district.trim()) {
    ElMessage.warning('请填写城市与区县')
    return
  }
  checking.value = true
  try {
    const res = await adminZoneCheck(check.city.trim(), check.district.trim())
    checkResult.value = res.data || null
  } finally {
    checking.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}
.page-desc {
  margin: 0;
  color: #909399;
  font-size: 13px;
  line-height: 1.6;
  max-width: 980px;
}
.check-card {
  margin-top: 0;
}
.zones-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  align-items: start;
}
.zones-card :deep(.el-card__body) {
  padding: 12px;
}
.check-head h3 {
  margin: 0 0 4px;
  font-size: 15px;
}
.check-head p {
  margin: 0;
  color: #909399;
  font-size: 13px;
}
.check-row {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 10px;
  margin-top: 12px;
}
.check-row :deep(.el-input) {
  width: 100%;
}
.check-result {
  font-size: 13px;
}
.check-result.is-ok {
  color: #18a058;
}
.check-result.is-no {
  color: #e6a23c;
}
.check-warn {
  font-size: 13px;
  color: #e6a23c;
  background: #fdf6ec;
  padding: 2px 8px;
  border-radius: 4px;
}
.form-hint {
  font-size: 12px;
  color: #909399;
  line-height: 1.5;
  margin-top: 4px;
}
@media (max-width: 1320px) {
  .zones-grid {
    grid-template-columns: 1fr;
  }
}
</style>
