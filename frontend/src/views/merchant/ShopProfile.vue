<template>
  <div class="shop-profile">
    <p class="page-intro">
      门店地址与经纬度用于就近派单、距离与预计送达时间计算；配送半径限制接单范围。
      冷链资质与审核状态由平台维护，这里只读。
    </p>

    <el-card shadow="never" v-loading="loading">
      <el-form ref="formRef" :model="form" :rules="rules" label-width="110px" class="shop-form">
        <el-form-item label="店铺名称" prop="shopName">
          <el-input v-model="form.shopName" maxlength="40" show-word-limit />
        </el-form-item>
        <el-form-item label="联系人" prop="contactName">
          <el-input v-model="form.contactName" maxlength="20" />
        </el-form-item>
        <el-form-item label="联系电话" prop="contactPhone">
          <el-input v-model="form.contactPhone" maxlength="11" placeholder="11 位手机号" />
        </el-form-item>
        <el-form-item label="配送半径" prop="deliveryRadiusKm">
          <el-input-number v-model="form.deliveryRadiusKm" :min="1" :max="50" :step="1" />
          <span class="unit">公里</span>
        </el-form-item>
        <el-form-item class="span-2" label="店铺简介" prop="description">
          <el-input v-model="form.description" type="textarea" :rows="3" maxlength="200" show-word-limit />
        </el-form-item>
        <el-form-item class="span-2" label="门店地址" prop="address">
          <el-input v-model="form.address" maxlength="120" placeholder="如：四川省成都市双流区航空港南路 88 号" />
        </el-form-item>
        <el-form-item class="span-2" label="经纬度">
          <div class="geo-row">
            <el-input v-model="form.latitude" placeholder="纬度，如 30.5789" style="width: 180px" />
            <el-input v-model="form.longitude" placeholder="经度，如 103.9476" style="width: 180px" />
            <el-button :loading="geocoding" @click="autoGeo">根据地址自动定位</el-button>
          </div>
          <div class="form-hint">保存时系统会按地址自动解析定位；解析失败不影响保存，也可手动填写</div>
        </el-form-item>
        <el-form-item class="span-2" label="平台状态">
          <div class="status-row">
            <el-tag size="small" :type="form.auditStatus === 'APPROVED' ? 'success' : 'info'">
              审核：{{ auditText }}
            </el-tag>
            <el-tag size="small" :type="form.coldChainCertified ? 'success' : 'info'" effect="plain">
              冷链资质：{{ form.coldChainCertified ? '已认证' : '未认证' }}
            </el-tag>
            <el-tag size="small" :type="form.halfHourEnabled ? 'success' : 'info'" effect="plain">
              半小时达：{{ form.halfHourEnabled ? '已开启' : '未开启' }}（在经营概览里切换）
            </el-tag>
          </div>
          <div v-if="form.auditRemark" class="form-hint">{{ form.auditRemark }}</div>
        </el-form-item>
        <el-form-item class="span-2">
          <el-button type="primary" :loading="saving" :disabled="!dirty" @click="submit">保存</el-button>
          <el-button :disabled="!dirty || saving" @click="load">撤销更改</el-button>
          <el-tag v-if="dirty" size="small" type="warning" effect="plain" class="dirty-tag">有未保存的更改</el-tag>
        </el-form-item>
      </el-form>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { merchantShopProfile, merchantShopProfileUpdate } from '@/api/merchant'

const loading = ref(false)
const saving = ref(false)
const geocoding = ref(false)
const formRef = ref(null)
const form = reactive({
  shopName: '',
  description: '',
  contactName: '',
  contactPhone: '',
  address: '',
  latitude: '',
  longitude: '',
  deliveryRadiusKm: 10,
  halfHourEnabled: false,
  coldChainCertified: false,
  auditStatus: 'NONE',
  auditRemark: ''
})
const rules = {
  shopName: [
    { required: true, message: '请填写店铺名称', trigger: 'blur' },
    { min: 2, max: 40, message: '店铺名称需为 2-40 个字符', trigger: 'blur' }
  ],
  address: [
    { required: true, message: '请填写门店地址', trigger: 'blur' },
    { min: 4, max: 120, message: '门店地址需为 4-120 个字符', trigger: 'blur' }
  ],
  contactPhone: [
    { pattern: /^1[3-9]\d{9}$/, message: '联系电话需为 11 位手机号', trigger: 'blur' }
  ],
  deliveryRadiusKm: [{ required: true, message: '请填写配送半径', trigger: 'blur' }]
}
// 未保存改动检测：改完不点保存就切走会静默丢失，这里让状态可见
const snapshot = ref('')
const formState = () =>
  JSON.stringify([
    form.shopName, form.description, form.contactName, form.contactPhone, form.address,
    String(form.latitude), String(form.longitude), Number(form.deliveryRadiusKm)
  ])
const dirty = computed(() => snapshot.value !== '' && snapshot.value !== formState())

const auditText = computed(
  () => ({ APPROVED: '已通过', PENDING: '待审核', REJECTED: '未通过', NONE: '未入驻' })[form.auditStatus] || form.auditStatus
)

async function load() {
  loading.value = true
  try {
    const res = await merchantShopProfile()
    const d = res.data || {}
    Object.assign(form, {
      shopName: d.shopName || '',
      description: d.description || '',
      contactName: d.contactName || '',
      contactPhone: d.contactPhone || '',
      address: d.address || '',
      latitude: d.latitude == null ? '' : String(d.latitude),
      longitude: d.longitude == null ? '' : String(d.longitude),
      deliveryRadiusKm: Number(d.deliveryRadiusKm || 10),
      halfHourEnabled: !!d.halfHourEnabled,
      coldChainCertified: !!d.coldChainCertified,
      auditStatus: d.auditStatus || 'NONE',
      auditRemark: d.auditRemark || ''
    })
    snapshot.value = formState()
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (!formRef.value) return
  await formRef.value.validate()
  saving.value = true
  try {
    await merchantShopProfileUpdate({
      shopName: form.shopName,
      description: form.description,
      contactName: form.contactName,
      contactPhone: form.contactPhone,
      address: form.address,
      latitude: form.latitude === '' ? null : Number(form.latitude),
      longitude: form.longitude === '' ? null : Number(form.longitude),
      deliveryRadiusKm: form.deliveryRadiusKm
    })
    ElMessage.success('店铺资料已保存')
    await load()
  } finally {
    saving.value = false
  }
}

// 前端只做「清空坐标 + 提示后端解析」，真正的解析在保存时由服务端完成，避免多一条高德调用路径
function autoGeo() {
  geocoding.value = true
  form.latitude = ''
  form.longitude = ''
  geocoding.value = false
  ElMessage.info('已清空坐标，保存时会按门店地址自动解析')
}

onMounted(load)
</script>

<style scoped>
.page-intro {
  margin: 0 0 16px;
  color: #909399;
  font-size: 13px;
  line-height: 1.6;
  max-width: 980px;
}
/* 双列表单：短字段并排，长字段与状态区通栏，右侧不再留半屏空白 */
.shop-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  column-gap: 28px;
}
.shop-form .span-2 {
  grid-column: 1 / -1;
}
.shop-form :deep(.el-form-item) {
  margin-bottom: 20px;
}
.shop-form :deep(.el-form-item__content) {
  min-width: 0;
}
@media (max-width: 900px) {
  .shop-form {
    grid-template-columns: 1fr;
  }
}
.geo-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.unit {
  margin-left: 8px;
  color: #909399;
  font-size: 13px;
}
.status-row {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.dirty-tag {
  margin-left: 10px;
}
.form-hint {
  font-size: 12px;
  color: #909399;
  line-height: 1.5;
  margin-top: 4px;
}
</style>
