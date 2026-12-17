<template>
  <el-dialog
    :model-value="modelValue"
    title="发表评价"
    width="480px"
    @update:model-value="(val) => !val && $emit('update:modelValue', false)"
  >
    <el-form ref="formRef" :model="form" :rules="rules" label-width="70px">
      <el-form-item label="评分">
        <el-rate v-model="form.rating" :texts="['很差', '较差', '一般', '满意', '非常满意']" show-text />
      </el-form-item>
      <el-form-item label="评价内容" prop="content">
        <el-input
          v-model="form.content"
          type="textarea"
          :rows="4"
          maxlength="500"
          show-word-limit
          placeholder="说说商品新鲜度、口感、物流体验吧～"
        />
      </el-form-item>
      <el-form-item label="匿名">
        <el-checkbox v-model="anonymousBool">匿名评价（不显示昵称）</el-checkbox>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="$emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="onSubmit">发布评价</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { createReview } from '@/api/review'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** 待评价的订单明细 */
  orderItem: { type: Object, default: null }
})

const emit = defineEmits(['update:modelValue', 'submitted'])

const formRef = ref(null)
const submitting = ref(false)
const anonymousBool = ref(false)

const form = reactive({
  rating: 5,
  content: ''
})

const rules = {
  content: [{ required: true, message: '请填写评价内容', trigger: 'blur' }]
}

watch(
  () => props.modelValue,
  (val) => {
    if (val) {
      form.rating = 5
      form.content = ''
      anonymousBool.value = false
    }
  }
)

async function onSubmit() {
  if (!formRef.value) return
  try { await formRef.value.validate() } catch { return }
  submitting.value = true
  try {
    await createReview({
      orderItemId: props.orderItem.id,
      rating: form.rating,
      content: form.content,
      anonymous: anonymousBool.value ? 1 : 0
    })
    ElMessage.success('评价发布成功')
    emit('update:modelValue', false)
    emit('submitted', props.orderItem.id)
  } catch (e) {
    // 重复评价等错误由拦截器统一提示
  } finally {
    submitting.value = false
  }
}
</script>
