<template>
  <div class="admin-zones">
    <header class="page-head">
      <el-button style="margin-left:auto" @click="openBatch">批量导入</el-button>
      <el-button type="primary" @click="openCreate">新增区域</el-button>
    </header>

    <div class="zones-grid">
      <el-card shadow="never" v-loading="loading" class="zones-card">
        <div class="zone-filter">
          <el-input v-model="filter.city" placeholder="按城市筛选，如：成都市" clearable style="width: 220px" />
          <el-select v-model="filter.source" style="width: 180px">
            <el-option label="全部区域" value="" />
            <el-option label="结构化区县" value="STRUCTURED" />
            <el-option label="待迁移文本区域" value="LEGACY" />
          </el-select>
          <el-button @click="load(true)">查询</el-button>
        </div>
        <el-alert
          v-if="errorText"
          type="error"
          :closable="false"
          show-icon
          :title="errorText"
          class="result-alert"
        />
        <el-table ref="tableRef" :data="zones" size="default" empty-text="暂无符合条件的配送区域">
          <el-table-column prop="city" label="城市" width="90" />
          <el-table-column label="省份" width="90">
            <template #default="{ row }">{{ row.province || '—' }}</template>
          </el-table-column>
          <el-table-column label="区县" min-width="150" show-overflow-tooltip>
            <template #default="{ row }">{{ row.district ? row.district.split(',').join('、') : '—' }}</template>
          </el-table-column>
          <el-table-column prop="zoneName" label="区域名称" min-width="180" show-overflow-tooltip />
          <el-table-column label="来源" width="90">
            <template #default="{ row }">
              <el-tag size="small" :type="row.district ? 'success' : 'warning'" effect="plain">
                {{ row.district ? '结构化' : '文本（旧）' }}
              </el-tag>
            </template>
          </el-table-column>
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
        </div>
        <!-- 覆盖检查结果区：点击检查后滚动到这里，加载/无结果/出错三态明确 -->
        <div ref="checkResultRef" v-loading="checking" class="check-result-panel">
          <el-alert
            v-if="checkError"
            type="error"
            :closable="false"
            show-icon
            :title="checkError"
            class="result-alert"
          />
          <template v-else-if="checkResult">
            <span class="check-result" :class="checkResult.covered ? 'is-ok' : 'is-no'">
              {{ checkResult.covered ? '可下单（冷链支持）' : '不可冷链下单' }}：{{
                checkResult.zoneName || checkResult.reason
              }}{{ checkResult.legacy ? '（文本回退命中）' : '' }}
            </span>
            <span
              v-if="checkResult.matches && checkResult.matches.length > 1"
              class="check-warn"
            >
              命中 {{ checkResult.matches.length }} 条区域（{{ checkResult.matches.join('、') }}），按列表顺序取第一条，请清理重叠
            </span>
          </template>
          <span v-else-if="!checking" class="check-empty">
            填写城市与区县后点击「检查」，判定结果会显示在这里
          </span>
        </div>
      </el-card>
    </div>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑配送区域' : '新增配送区域'" width="520px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="96px">
        <el-form-item label="省份">
          <el-input v-model="form.province" placeholder="如：四川省（可选，用于覆盖审计）" maxlength="50" />
        </el-form-item>
        <el-form-item label="城市" prop="city">
          <el-input v-model="form.city" placeholder="如：成都市" maxlength="10" />
        </el-form-item>
        <el-form-item label="区县">
          <el-input v-model="form.district" placeholder="如：双流区,温江区（多个用英文逗号分隔）" maxlength="200" />
          <div class="form-hint">填了区县即按结构化匹配，新增区县只需改这里的数据，不用改代码；留空则沿用区域名称文本匹配</div>
        </el-form-item>
        <el-form-item label="区域名称">
          <el-input v-model="form.zoneName" placeholder="留空时按「城市（区县）」自动生成" maxlength="40" />
          <div class="form-hint">名称仅用于展示与旧数据兼容，判定优先看上面的区县字段</div>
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

    <el-dialog v-model="batch.visible" title="批量导入配送区域" width="640px">
      <div class="batch-hint">
        每行一个区域，逗号分隔：<b>省份,城市,区县,冷链(1/0),半小时达(1/0),配送费,起送价</b><br />
        不填省份时可省略第一列（共 6 列）。区县支持多个，用逗号分隔，例如：<br />
        <code>四川省,成都市,天府新区,1,1,5,29</code>
      </div>
      <el-input
        v-model="batch.text"
        type="textarea"
        :rows="10"
        placeholder="四川省,成都市,天府新区,1,1,5,29&#10;四川省,成都市,双流区,1,0,6,39"
      spellcheck="false"
      style="font-family: monospace"
      @input="batch.error = ''"
      class="batch-text"
      />
      <div v-if="batch.error" class="batch-error">{{ batch.error }}</div>
      <template #footer>
        <el-button @click="batch.visible = false">取消</el-button>
        <el-button type="primary" :loading="batch.importing" @click="submitBatch">导入</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { scrollToResult } from '@/utils/scrollToResult'
import {
  adminZoneList,
  adminZoneCreate,
  adminZoneUpdate,
  adminZoneRemove,
  adminZoneCheck,
  adminZoneBatchImport
} from '@/api/admin'

const loading = ref(false)
const saving = ref(false)
const zones = ref([])
const dialogVisible = ref(false)
const editingId = ref(null)
const formRef = ref(null)
const filter = reactive({ city: '', source: '' })
const form = reactive({
  city: '',
  province: '',
  district: '',
  zoneName: '',
  coldChainSupported: 0,
  halfHourSupported: 0,
  deliveryFee: 0,
  minOrderAmount: 0
})
const rules = {
  city: [{ required: true, message: '请填写城市', trigger: 'blur' }],
  deliveryFee: [{ required: true, message: '请填写配送费', trigger: 'blur' }],
  minOrderAmount: [{ required: true, message: '请填写起送价', trigger: 'blur' }]
}
const batch = reactive({ visible: false, text: '', importing: false, error: '' })

const check = reactive({ city: '', district: '' })
const checking = ref(false)
const checkResult = ref(null)
const tableRef = ref(null)
const checkResultRef = ref(null)
const errorText = ref('')
const checkError = ref('')

/** 统一提取后端错误文案 */
function errMsg(e) {
  return e?.response?.data?.message || e?.message || '未知错误'
}

async function load(shouldScroll = false) {
  loading.value = true
  errorText.value = ''
  try {
    const res = await adminZoneList({
      city: filter.city.trim() || undefined,
      source: filter.source || undefined
    })
    zones.value = res.data || []
  } catch (e) {
    zones.value = []
    errorText.value = '加载失败：' + errMsg(e)
  } finally {
    loading.value = false
  }
  // 仅用户主动查询时滚动到结果区，首次进入不滚动
  if (shouldScroll) await scrollToResult(tableRef)
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    city: '',
    province: '',
    district: '',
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
    city: row.city || '',
    province: row.province || '',
    district: row.district || '',
    zoneName: row.zoneName || '',
    coldChainSupported: Number(row.coldChainSupported) === 1 ? 1 : 0,
    halfHourSupported: Number(row.halfHourSupported) === 1 ? 1 : 0,
    deliveryFee: Number(row.deliveryFee || 0),
    minOrderAmount: Number(row.minOrderAmount || 0)
  })
  dialogVisible.value = true
}

async function submit() {
  if (!formRef.value) return
  try { await formRef.value.validate() } catch { return }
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

function openBatch() {
  batch.text = ''
  batch.error = ''
  batch.visible = true
}

function parseBatchRows(text) {
  const rows = []
  const errors = []
  text.split(/\r?\n/).forEach((line, idx) => {
    const raw = line.trim()
    if (!raw || raw.startsWith('#')) return
    const cols = raw.split(/[,，]/).map((s) => s.trim())
    const rowNo = idx + 1
    if (cols.length !== 6 && cols.length !== 7) {
      errors.push(`第 ${rowNo} 行：需要 6 或 7 列，实际 ${cols.length} 列`)
      return
    }
    const offset = cols.length === 7 ? 1 : 0
    const row = {
      province: offset ? cols[0] : '',
      city: cols[offset],
      district: cols[offset + 1],
      coldChainSupported: Number(cols[offset + 2]),
      halfHourSupported: Number(cols[offset + 3]),
      deliveryFee: Number(cols[offset + 4]),
      minOrderAmount: Number(cols[offset + 5])
    }
    if (!row.city || !row.district) {
      errors.push(`第 ${rowNo} 行：城市与区县不能为空`)
      return
    }
    if (![0, 1].includes(row.coldChainSupported) || ![0, 1].includes(row.halfHourSupported)) {
      errors.push(`第 ${rowNo} 行：冷链与半小时达只能是 0 或 1`)
      return
    }
    if (Number.isNaN(row.deliveryFee) || Number.isNaN(row.minOrderAmount)
      || row.deliveryFee < 0 || row.minOrderAmount < 0) {
      errors.push(`第 ${rowNo} 行：配送费与起送价必须是不小于 0 的数字`)
      return
    }
    rows.push(row)
  })
  return { rows, errors }
}

async function submitBatch() {
  const { rows, errors } = parseBatchRows(batch.text)
  if (errors.length) {
    batch.error = errors.slice(0, 5).join('；')
    return
  }
  if (!rows.length) {
    batch.error = '没有可导入的数据行'
    return
  }
  batch.importing = true
  try {
    const res = await adminZoneBatchImport(rows)
    ElMessage.success(`已导入 ${res.data?.created ?? rows.length} 条配送区域`)
    batch.visible = false
    await load()
    if (check.city && check.district) await runCheck()
  } finally {
    batch.importing = false
  }
}

async function runCheck() {
  if (!check.city.trim() || !check.district.trim()) {
    ElMessage.warning('请填写城市与区县')
    return
  }
  checking.value = true
  checkError.value = ''
  try {
    const res = await adminZoneCheck(check.city.trim(), check.district.trim())
    checkResult.value = res.data || null
  } catch (e) {
    checkResult.value = null
    checkError.value = '加载失败：' + errMsg(e)
  } finally {
    checking.value = false
  }
  // 检查结果渲染在下方，主动滚动让用户看到
  await scrollToResult(checkResultRef)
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
.zone-filter {
  display: flex;
  gap: 8px;
  margin-bottom: 10px;
}
.batch-hint {
  font-size: 13px;
  color: #606266;
  line-height: 1.8;
  background: #f5f7fa;
  border-radius: 4px;
  padding: 8px 12px;
  margin-bottom: 10px;
}
.batch-hint code {
  color: #18a058;
}
.batch-text :deep(textarea) {
  font-family: Consolas, Monaco, monospace;
}
.batch-error {
  margin-top: 8px;
  font-size: 13px;
  color: #f56c6c;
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
.result-alert {
  margin-bottom: 10px;
}
.check-result-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 12px;
  min-height: 36px;
}
.check-empty {
  font-size: 13px;
  color: #909399;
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
