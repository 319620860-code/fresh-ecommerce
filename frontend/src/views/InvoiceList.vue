<template>
  <div class="page-container invoice-page">
    <el-card class="custom-card">
      <template #header>
        <div class="head">
          <span>我的发票</span>
          <div class="head-actions">
            <el-button size="small" text @click="$router.push('/profile')">返回个人中心</el-button>
            <el-button size="small" @click="$router.push('/orders')">去订单开票</el-button>
          </div>
        </div>
      </template>

      <el-empty
        v-if="!loading && !rows.length"
        description="还没有发票。在订单详情页点击「申请开票」即可开具电子发票。"
      />
      <el-table v-else :data="rows" v-loading="loading" border stripe>
        <el-table-column prop="orderNo" label="订单号" width="200" />
        <el-table-column label="类型" width="90">
          <template #default="{ row }">{{ row.type === 'COMPANY' ? '企业' : '个人' }}</template>
        </el-table-column>
        <el-table-column prop="title" label="发票抬头" min-width="160" show-overflow-tooltip />
        <el-table-column label="金额" width="110" align="right">
          <template #default="{ row }">¥{{ money(row.amount) }}</template>
        </el-table-column>
        <el-table-column label="发票号码" width="190">
          <template #default="{ row }">{{
            row.invoiceNo || (row.status === 'CANCELLED' ? '—' : '待开票')
          }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="tagType(row.status)" size="small">{{ statusText(row) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="申请时间" width="170">
          <template #default="{ row }">{{ shortTime(row.applyTime) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'ISSUED'"
              link
              type="primary"
              @click="viewInvoice(row)"
              >查看发票</el-button
            >
            <span v-else-if="row.status === 'APPLIED'" class="muted-tip">开具后可查看</span>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 电子发票预览 -->
    <el-dialog v-model="previewVisible" title="电子发票预览" width="720px" align-center>
      <div class="inv-preview">
        <canvas ref="invCanvas" width="1000" height="600" class="inv-canvas" />
      </div>
      <template #footer>
        <el-button @click="previewVisible = false">关闭</el-button>
        <el-button type="primary" @click="downloadInvoice">下载 PNG</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { nextTick, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { invoiceMine } from '@/api/invoice'
import { INVOICE, ALPHA } from '@/utils/brandPalette'

const rows = ref([])
const loading = ref(false)
const previewVisible = ref(false)
const invCanvas = ref(null)
const current = ref(null)

function money(v) {
  return Number(v || 0).toFixed(2)
}

function shortTime(t) {
  return t ? String(t).replace('T', ' ').substring(0, 19) : ''
}

function statusText(row) {
  // 未生成发票号就作废的，是「申请被驳回」；已开票后作废才是红冲
  if (row.status === 'CANCELLED') return row.invoiceNo ? '已红冲' : '已驳回'
  return { APPLIED: '待开票', ISSUED: '已开票' }[row.status] || row.status
}

function tagType(s) {
  return { APPLIED: 'warning', ISSUED: 'success', CANCELLED: 'info' }[s] || 'info'
}

/* ---------- 电子发票 canvas 绘制与下载 ---------- */

/** 金额转人民币大写（演示级：支持到分） */
function rmbUpper(n) {
  const digits = '零壹贰叁肆伍陆柒捌玖'
  const units = ['', '拾', '佰', '仟']
  const bigUnits = ['', '万', '亿']
  const [intPart, decPart] = Number(n).toFixed(2).split('.')
  let intStr = ''
  const groups = []
  for (let i = intPart.length; i > 0; i -= 4) groups.unshift(intPart.slice(Math.max(0, i - 4), i))
  groups.forEach((g, gi) => {
    let s = ''
    let zero = false
    for (let i = 0; i < g.length; i++) {
      const d = Number(g[i])
      if (d === 0) {
        zero = intStr.length > 0
      } else {
        if (zero) {
          intStr += '零'
          zero = false
        }
        intStr += digits[d] + units[g.length - 1 - i]
      }
    }
    if (s || intStr) intStr += bigUnits[groups.length - 1 - gi]
    void zero
  })
  intStr = intStr || '零'
  const jiao = Number(decPart[0])
  const fen = Number(decPart[1])
  let decStr = ''
  if (jiao === 0 && fen === 0) decStr = '整'
  else {
    if (jiao > 0) decStr += digits[jiao] + '角'
    else if (fen > 0) decStr += '零'
    if (fen > 0) decStr += digits[fen] + '分'
  }
  return `人民币${intStr}元${decStr}`
}

function drawInvoice(canvas, inv) {
  const ctx = canvas.getContext('2d')
  const W = canvas.width
  const H = canvas.height
  ctx.clearRect(0, 0, W, H)
  // 底色
  ctx.fillStyle = INVOICE.bg
  ctx.fillRect(0, 0, W, H)
  // 边框（发票监制线风格）
  ctx.strokeStyle = INVOICE.primary
  ctx.lineWidth = 3
  ctx.strokeRect(24, 24, W - 48, H - 48)
  ctx.lineWidth = 1
  ctx.strokeRect(32, 32, W - 64, H - 64)

  // 标题
  ctx.fillStyle = INVOICE.primary
  ctx.font = 'bold 40px "Microsoft YaHei", sans-serif'
  ctx.textAlign = 'center'
  ctx.fillText('电子发票（普通发票）', W / 2, 96)
  ctx.strokeStyle = INVOICE.primary
  ctx.beginPath()
  ctx.moveTo(W / 2 - 220, 112)
  ctx.lineTo(W / 2 + 220, 112)
  ctx.stroke()

  // 发票号码 / 日期（标题下方右侧，避免与标题重叠）
  ctx.font = '18px "Microsoft YaHei", sans-serif'
  ctx.textAlign = 'right'
  ctx.fillStyle = INVOICE.text
  ctx.fillText(`发票号码：${inv.invoiceNo || '-'}`, W - 60, 150)
  ctx.fillText(`开票日期：${shortTime(inv.issueTime).substring(0, 10)}`, W - 60, 178)

  // 购买方区块
  ctx.textAlign = 'left'
  ctx.fillStyle = INVOICE.textMuted
  ctx.font = '18px "Microsoft YaHei", sans-serif'
  ctx.fillText('购买方', 60, 160)
  ctx.fillStyle = INVOICE.text
  ctx.font = '20px "Microsoft YaHei", sans-serif'
  ctx.fillText(
    `名  称：${inv.title || '-'}`,
    84,
    206
  )
  if (inv.type === 'COMPANY' && inv.taxNo) {
    ctx.fillText(`统一社会信用代码/纳税人识别号：${inv.taxNo}`, 84, 242)
  } else {
    ctx.fillText('纳税人识别号：—', 84, 242)
  }

  // 项目表格
  const tableTop = 300
  ctx.fillStyle = INVOICE.tint
  ctx.fillRect(60, tableTop, W - 120, 40)
  ctx.strokeStyle = INVOICE.border
  ctx.strokeRect(60, tableTop, W - 120, 140)
  ;[
    ['项目名称', 84],
    ['规格', 460],
    ['数量', 640],
    ['金额（元）', 800]
  ].forEach(([label, x]) => {
    ctx.fillStyle = INVOICE.text
    ctx.font = 'bold 19px "Microsoft YaHei", sans-serif'
    ctx.fillText(label, x, tableTop + 27)
  })
  ctx.font = '19px "Microsoft YaHei", sans-serif'
  ctx.fillText(inv.content || '生鲜商品', 84, tableTop + 78)
  ctx.fillText('—', 460, tableTop + 78)
  ctx.fillText('1', 640, tableTop + 78)
  ctx.fillText(`¥${money(inv.amount)}`, 800, tableTop + 78)

  // 价税合计
  ctx.font = 'bold 22px "Microsoft YaHei", sans-serif'
  ctx.fillStyle = INVOICE.danger
  ctx.fillText(`价税合计（大写）  ${rmbUpper(inv.amount)}`, 60, tableTop + 178)
  ctx.fillText(`（小写）¥${money(inv.amount)}`, W - 320, tableTop + 178)

  // 销售方
  ctx.font = '18px "Microsoft YaHei", sans-serif'
  ctx.fillStyle = INVOICE.textMuted
  ctx.fillText('销售方', 60, tableTop + 214)
  ctx.fillStyle = INVOICE.text
  ctx.font = '20px "Microsoft YaHei", sans-serif'
  ctx.fillText('名  称：成都鲜达生鲜电子商务有限公司（演示）', 84, tableTop + 252)

  // 底部说明 + 演示水印
  ctx.fillStyle = INVOICE.textFaint
  ctx.font = '15px "Microsoft YaHei", sans-serif'
  ctx.textAlign = 'center'
  ctx.fillText('本票为演示环境生成的电子发票样例，不作为报销凭证', W / 2, H - 26)
  ctx.save()
  ctx.translate(W / 2, H / 2)
  ctx.rotate(-0.3)
  ctx.font = 'bold 90px "Microsoft YaHei", sans-serif'
  ctx.fillStyle = ALPHA.stampInk
  ctx.fillText('演示发票', 0, 30)
  ctx.restore()
}

function viewInvoice(row) {
  current.value = row
  previewVisible.value = true
  nextTick(() => {
    if (invCanvas.value) drawInvoice(invCanvas.value, row)
  })
}

function downloadInvoice() {
  if (!invCanvas.value || !current.value) return
  const a = document.createElement('a')
  a.href = invCanvas.value.toDataURL('image/png')
  a.download = `电子发票-${current.value.invoiceNo || current.value.orderNo}.png`
  a.click()
  ElMessage.success('发票图片已下载')
}

onMounted(async () => {
  loading.value = true
  try {
    const res = await invoiceMine()
    rows.value = res.data || []
  } catch (e) {
    console.warn('[InvoiceList] 发票列表加载失败', e)
    rows.value = []
  } finally {
    loading.value = false
  }
})
</script>

<style scoped>
.invoice-page {
  padding-bottom: 24px;
}

.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.muted-tip {
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.inv-preview {
  display: flex;
  justify-content: center;
}

.inv-canvas {
  width: 100%;
  max-width: 660px;
  border: 1px solid var(--border-1);
  border-radius: 6px;
}

/* 发票操作是移动端主操作：small/link 按钮实测 24/28px，补足到 32px 热区 */
.el-button--small,
.el-button.is-link {
  min-height: 32px;
  padding: 8px 12px;
}
</style>
