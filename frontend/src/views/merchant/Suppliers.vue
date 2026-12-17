<template>
  <div class="merchant-suppliers">
    <el-card shadow="never">
      <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px">
        <span class="hint">供应商档案：采购入库时可选关联；证件过期后系统将拦截入库并推送提醒</span>
        <el-button type="primary" @click="openCreate">新增供应商</el-button>
      </div>

      <el-table :data="displayRows" v-loading="loading" border stripe empty-text="还没有供应商：点右上角「新增供应商」录入，或清除筛选">
        <el-table-column prop="name" label="供应商名称" min-width="150" show-overflow-tooltip />
        <el-table-column label="资质状态" width="90">
          <template #default="{ row }">
            <el-tag :type="statusTag(row.qualificationStatus)" size="small">
              {{ statusText(row.qualificationStatus) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="creditCode" label="统一社会信用代码" width="165" show-overflow-tooltip />
        <el-table-column label="主体要素（法人 / 开户行）" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.legalRepresentative || '—' }} / {{ row.bankName || '—' }}
          </template>
        </el-table-column>
        <el-table-column label="资质有效期（执照 / 食品许可）" min-width="180">
          <template #default="{ row }">
            <span :class="{ 'expiry-warn': row.qualificationStatus === 'EXPIRED' }">
              {{ row.licenseExpiry || '长期' }} / {{ row.foodLicenseExpiry || '长期' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="contact" label="联系人" width="80" />
        <el-table-column prop="phone" label="联系电话" width="130" />
        <el-table-column prop="remark" label="备注" min-width="110" show-overflow-tooltip />
        <el-table-column label="操作" width="115" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="danger" @click="onDelete(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <!-- 分页：右下角，供应商增多时避免页面无限拉长 -->
      <div class="pager" v-if="total > 0">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[10, 20, 50]"
          layout="total, sizes, prev, pager, next"
          background
          @size-change="onSizeChange"
        />
      </div>
    </el-card>

    <el-dialog v-model="dialogVisible" :title="editingId ? '编辑供应商' : '新增供应商'" width="560px">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="130px">
        <el-form-item label="供应商名称" prop="name">
          <el-input v-model="form.name" maxlength="50" />
        </el-form-item>
        <el-form-item label="统一社会信用代码" prop="creditCode">
          <el-input v-model="form.creditCode" maxlength="18" placeholder="18 位数字或大写字母（选填）" />
        </el-form-item>
        <el-form-item label="法定代表人">
          <el-input v-model="form.legalRepresentative" maxlength="50" placeholder="与营业执照一致（选填）" />
        </el-form-item>
        <el-form-item label="开户行">
          <el-input v-model="form.bankName" maxlength="100" placeholder="开户行名称，与开票信息一致（选填）" />
        </el-form-item>
        <el-form-item label="营业执照编号">
          <el-input v-model="form.licenseNo" maxlength="64" placeholder="选填" />
        </el-form-item>
        <el-form-item label="营业执照到期">
          <el-date-picker
            v-model="form.licenseExpiry"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="留空视为长期有效"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="食品经营许可证">
          <el-input v-model="form.foodLicenseNo" maxlength="64" placeholder="许可证编号（选填）" />
        </el-form-item>
        <el-form-item label="食品许可到期">
          <el-date-picker
            v-model="form.foodLicenseExpiry"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="留空视为长期有效"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="联系人">
          <el-input v-model="form.contact" maxlength="20" />
        </el-form-item>
        <el-form-item label="联系电话">
          <el-input v-model="form.phone" maxlength="11" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.remark" type="textarea" :rows="2" maxlength="100" placeholder="如：主营草莓/蓝莓浆果类" />
        </el-form-item>
        <el-alert
          title="任一证件过期后，该供应商的采购入库会被系统拦截，并在到期前 30 天收到站内信提醒。"
          type="info"
          :closable="false"
          show-icon
        />
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSave">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, computed, watch, onMounted, reactive } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { supplierList, supplierCreate, supplierUpdate, supplierDelete } from '@/api/merchant'

const rows = ref([])
const loading = ref(false)
const dialogVisible = ref(false)
const saving = ref(false)
const editingId = ref(null)
const formRef = ref(null)
const form = reactive({
  name: '',
  contact: '',
  phone: '',
  creditCode: '',
  legalRepresentative: '',
  bankName: '',
  licenseNo: '',
  licenseExpiry: '',
  foodLicenseNo: '',
  foodLicenseExpiry: '',
  remark: ''
})
const rules = {
  name: [{ required: true, message: '请填写供应商名称', trigger: 'blur' }],
  creditCode: [
    {
      validator: (rule, value, callback) => {
        if (!value || /^[0-9A-Z]{18}$/.test(value)) callback()
        else callback(new Error('统一社会信用代码应为 18 位数字或大写字母'))
      },
      trigger: 'blur'
    }
  ]
}

function statusText(status) {
  return { VERIFIED: '已核验', EXPIRED: '已过期', UNVERIFIED: '待完善' }[status] || '待完善'
}

function statusTag(status) {
  return { VERIFIED: 'success', EXPIRED: 'danger', UNVERIFIED: 'info' }[status] || 'info'
}

// 分页状态（客户端分页）：供应商增多时表格不再无限拉长页面
const page = ref(1)
const pageSize = ref(10)
const total = computed(() => rows.value.length)
const displayRows = computed(() => rows.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))
// 数据刷新（新增/删除）后防止停在越界页码
watch(rows, (list) => { if (list.length > 0 && (page.value - 1) * pageSize.value >= list.length) page.value = 1 })

function onSizeChange() {
  page.value = 1
}

async function load() {
  loading.value = true
  try {
    const res = await supplierList()
    rows.value = res.data || []
  } catch (e) {
    console.warn('[merchant/Suppliers] 供应商列表加载失败', e)
    rows.value = []
  } finally {
    loading.value = false
  }
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    name: '', contact: '', phone: '', creditCode: '', legalRepresentative: '', bankName: '',
    licenseNo: '', licenseExpiry: '',
    foodLicenseNo: '', foodLicenseExpiry: '', remark: ''
  })
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, {
    name: row.name,
    contact: row.contact,
    phone: row.phone,
    creditCode: row.creditCode || '',
    legalRepresentative: row.legalRepresentative || '',
    bankName: row.bankName || '',
    licenseNo: row.licenseNo || '',
    licenseExpiry: row.licenseExpiry || '',
    foodLicenseNo: row.foodLicenseNo || '',
    foodLicenseExpiry: row.foodLicenseExpiry || '',
    remark: row.remark
  })
  dialogVisible.value = true
}

async function onSave() {
  if (!formRef.value) return
  try { await formRef.value.validate() } catch { return }
  saving.value = true
  try {
    if (editingId.value) {
      await supplierUpdate(editingId.value, form)
    } else {
      await supplierCreate(form)
    }
    ElMessage.success('供应商信息已保存')
    dialogVisible.value = false
    await load()
  } finally {
    saving.value = false
  }
}

async function onDelete(row) {
  await ElMessageBox.confirm(`确认删除供应商「${row.name}」？`, '提示', {
    type: 'warning',
    confirmButtonText: '删除',
    cancelButtonText: '取消'
  })
  await supplierDelete(row.id)
  ElMessage.success('已删除')
  await load()
}

onMounted(load)
</script>

<style scoped>
.hint {
  color: var(--text-4);
  font-size: 12px;
}

.expiry-warn {
  color: var(--el-color-danger);
  font-weight: 600;
}

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}
</style>
