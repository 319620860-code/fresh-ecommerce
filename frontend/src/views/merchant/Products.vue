<template>
  <div class="merchant-products">
    <el-card shadow="never">
      <div class="toolbar">
        <div class="filters">
          <el-input
            v-model="keyword"
            placeholder="搜索商品名"
            clearable
            style="width: 220px"
            @keyup.enter="manualLoad"
          />
          <el-select v-model="statusFilter" placeholder="状态" clearable style="width: 130px" @change="manualLoad">
            <el-option label="上架中" value="1" />
            <el-option label="已下架" value="0" />
          </el-select>
          <el-button type="primary" @click="manualLoad">查询</el-button>
        </div>
        <div style="display: flex; gap: 8px">
          <el-button :disabled="rows.length === 0" @click="doExport">导出 CSV</el-button>
          <el-button type="success" @click="openCreate">新建商品</el-button>
        </div>
      </div>

      <el-alert
        v-if="errorText"
        type="error"
        :closable="false"
        show-icon
        :title="errorText"
        class="result-alert"
      />

      <div class="table-grow">
        <el-table
          ref="tableRef"
          :data="rows"
          :row-class-name="rowClassName"
          v-loading="loading"
          border
          stripe
          max-height="100%"
          empty-text="暂无符合条件的商品"
        >
        <el-table-column prop="id" label="ID" width="70" />
        <el-table-column label="商品" min-width="200">
          <template #default="{ row }">
            <div class="prod-cell">
              <img v-if="isImageRef(row.mainImage)" :src="withImageVersion(row.mainImage)" class="prod-img" alt="" />
              <img v-else :src="PRODUCT_PLACEHOLDER" class="prod-img prod-img--ph" alt="暂无图片" />
              <div>
                <div class="prod-name">{{ row.name }}</div>
                <div class="prod-sub">{{ row.categoryName }}</div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="售价" width="110">
          <template #default="{ row }">¥{{ row.price }}</template>
        </el-table-column>
        <el-table-column prop="stock" label="库存" width="90" />
        <el-table-column prop="alertThreshold" label="预警阈值" width="100" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'">
              {{ row.status === 1 ? '上架中' : '已下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="sales" label="销量" width="80" />
        <el-table-column label="履约模式" width="110">
          <template #default="{ row }">
            <el-tooltip
              :content="row.fulfillmentMode === 'DROPSHIP'
                ? '产地直发：下单跳过门店仓库存，自动向供应商下发采购单；不支持半小时达'
                : '门店现货（店仓）：本地现货发货，可享半小时达'"
              placement="top"
            >
              <el-switch
                :model-value="row.fulfillmentMode === 'DROPSHIP'"
                inline-prompt
                active-text="直发"
                inactive-text="现货"
                @change="toggleFulfillmentMode(row)"
              />
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="280" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
            <el-button link type="primary" @click="openSpecs(row)">规格</el-button>
            <el-button link :type="row.status === 1 ? 'warning' : 'success'" @click="toggleStatus(row)">
              {{ row.status === 1 ? '下架' : '上架' }}
            </el-button>
            <el-button link type="danger" @click="remove(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      </div>

      <el-pagination
        v-model:current-page="page"
        :page-size="size"
        :total="total"
        layout="total, prev, pager, next"
        style="margin-top: 16px; justify-content: flex-end"
        @current-change="() => load()"
      />
    </el-card>

    <el-dialog v-model="dialogVisible" :title="editing ? '编辑商品' : '新建商品'" width="640px">
      <el-form :model="form" label-width="100px">
        <div class="dialog-section">
          <div class="dialog-section-title">基本信息</div>
          <el-form-item label="商品名称" required>
            <el-input v-model="form.name" placeholder="如：山东烟台红富士苹果 5kg" />
          </el-form-item>
          <el-form-item label="卖点">
            <el-input v-model="form.subtitle" />
          </el-form-item>
          <el-form-item label="分类" required>
            <el-select v-model="form.categoryId" placeholder="选择分类" style="width: 100%">
              <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
          </el-form-item>
        </div>
        <div class="dialog-section">
          <div class="dialog-section-title">
            价格与库存<span class="dialog-section-desc">售价、库存与缺货预警线</span>
          </div>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="售价" required>
              <el-input-number
                v-model="form.price"
                :min="0.01"
                :precision="2"
                :step="1"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="原价">
              <el-input-number
                v-model="form.originalPrice"
                :min="0"
                :precision="2"
                :step="1"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="库存" required>
              <el-input-number v-model="form.stock" :min="0" :step="1" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="预警阈值">
              <el-input-number v-model="form.alertThreshold" :min="0" :step="1" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        </div>
        <div class="dialog-section">
          <div class="dialog-section-title">
            规格与温控<span class="dialog-section-desc">标重、新鲜度与保质期</span>
          </div>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="单位">
              <el-input v-model="form.unit" placeholder="kg/盒/份" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="产地">
              <el-input v-model="form.originPlace" />
            </el-form-item>
          </el-col>
        </el-row>
        <!-- D2 规格透明：标重 + 允许偏差是缺重自动补差的比对依据，按重量售卖的生鲜建议填写 -->
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="标重(克)">
              <el-input-number
                v-model="form.specWeight"
                :min="0"
                :step="10"
                :precision="0"
                placeholder="如 600"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="允许偏差">
              <el-input-number
                v-model="form.weightTolerance"
                :min="0"
                :max="0.5"
                :step="0.01"
                :precision="2"
                placeholder="如 0.05 = 5%"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <!-- D6 场景适配：份量标签（一人食/家庭装），C 端支持「一人份」筛选 -->
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="份量标签">
              <el-select v-model="form.servingTag" placeholder="未标注" clearable style="width: 100%">
                <el-option label="一人份小包装" value="SMALL" />
                <el-option label="家庭装" value="FAMILY" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="新鲜度">
              <el-select v-model="form.freshnessLevel" style="width: 100%">
                <el-option label="生鲜" value="FRESH" />
                <el-option label="冰鲜" value="COLD" />
                <el-option label="冷冻" value="FROZEN" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="需冷链">
              <el-switch v-model="form.coldChainRequired" :active-value="1" :inactive-value="0" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="生产日期">
              <el-date-picker
                v-model="form.productionDate"
                type="date"
                value-format="YYYY-MM-DD"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="到期日期">
              <el-date-picker
                v-model="form.expiryDate"
                type="date"
                value-format="YYYY-MM-DD"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="保质期(天)">
          <el-input-number v-model="form.shelfLifeDays" :min="0" :step="1" />
        </el-form-item>
        </div>
        <div class="dialog-section">
          <div class="dialog-section-title">
            图文与资质<span class="dialog-section-desc">主图、详情图与质检报告</span>
          </div>
        <el-form-item label="商品主图">
          <div class="img-upload-block">
            <div
              class="img-upload-tile"
              :class="{ 'is-dragover': dragover }"
              title="点击上传 / 更换主图"
              @click="triggerPick"
              @dragover.prevent="dragover = true"
              @dragleave="dragover = false"
              @drop.prevent="onDrop"
            >
              <img v-if="form.mainImage && isImageRef(form.mainImage) && !isPdf(form.mainImage)" :src="withImageVersion(form.mainImage)" alt="商品主图" />
              <div v-else-if="form.mainImage && isPdf(form.mainImage)" class="tile-pdf">
                <span class="pdf-badge">PDF</span>
                <a :href="form.mainImage" target="_blank" class="tile-pdf-link">预览主图文档</a>
              </div>
              <div v-else class="tile-empty">
                <span class="tile-icon"><el-icon><Camera /></el-icon></span>
                点击或拖入图片 / PDF<br />JPG / PNG / WebP / PDF，≤5MB，≥600×600
              </div>
              <div v-if="form.mainImage" class="tile-mask">点击更换</div>
            </div>
            <div class="img-upload-tips">
              <p class="img-req"><span class="req-badge">上传要求</span> JPG / PNG / WebP / <b>PDF</b>，单张 ≤5MB；<b>图片</b>短边 ≥600px（建议 ≥800×800，1:1 最佳），低于门槛会被自动跳过；<b>PDF</b> 以文档形式展示，不进入裁剪编辑器</p>
              <p>图片上传后进入 <b>图片编辑器</b>：1:1 裁剪 + 生鲜预设调色，自动压缩转码，符合平台主图规范</p>
              <p>建议：白底或浅色背景、主体居中占比 ≥70%，突出鲜活色泽；白底图可点「AI 去背景」一键抠成透明底</p>
              <el-button v-if="isImageRef(form.mainImage)" link type="danger" @click.stop="clearMainImage">
                移除主图
              </el-button>
              <el-button
                v-if="isImageRef(form.mainImage) && !isPdf(form.mainImage)"
                link
                type="primary"
                :loading="bgRemoving"
                @click.stop="removeMainBg"
              >
                AI 去背景
              </el-button>
              <el-button
                v-if="isImageRef(form.mainImage) && !isPdf(form.mainImage)"
                link
                type="primary"
                :loading="mainEnhancing"
                :disabled="mainEnhancing"
                @click.stop="enhanceMainImage"
              >
                一键修图
              </el-button>
              <el-button
                v-if="mainEnhancedFrom && form.mainImage !== mainEnhancedFrom"
                link
                @click.stop="revertMainImage"
              >
                还原修图
              </el-button>
            </div>
          </div>
            <input
              ref="fileInput"
              type="file"
              accept="image/jpeg,image/png,image/webp,application/pdf"
              hidden
              @change="onFileChange"
            />
        </el-form-item>
        <el-form-item label="商品图集">
          <div
            class="gallery-upload"
            :class="{ 'is-dragover': galleryDragover }"
            @dragover.prevent="galleryDragover = true"
            @dragleave="galleryDragover = false"
            @drop.prevent="onGalleryDrop"
          >
            <div v-if="!gallery.length" class="gallery-empty">
              <span class="tile-icon"><el-icon><Picture /></el-icon></span>
              点击或拖入多张图片<br />批量上传详情图（每张 ≥600×600），支持统一调色
            </div>
            <div v-else class="gallery-grid">
              <div
                v-for="item in gallery"
                :key="item.id"
                class="gallery-item"
                :class="{ 'is-done': item.status === 'done', 'is-uploading': item.status === 'uploading' }"
                @click="editGalleryItem(item)"
              >
                <img v-if="!item.isPdf" :src="withImageVersion(item.url)" alt="图集图片" />
                <div v-else class="gi-pdf">
                  <span class="pdf-badge">PDF</span>
                  <a
                    :href="item.status === 'done' && item.path ? item.path : item.url"
                    target="_blank"
                    class="gi-pdf-link"
                    @click.stop
                  >{{ item.file?.name || '查看文档' }}</a>
                </div>
                <div class="gi-mask" @click.stop>
                  <el-button
                    v-if="!item.isPdf && item.status !== 'uploading'"
                    link
                    type="primary"
                    :disabled="item.enhancing"
                    @click="enhanceGalleryItem(item)"
                  >{{ item.enhancing ? '修图中…' : '一键修图' }}</el-button>
                  <el-button v-if="!item.isPdf" link type="primary" @click="editGalleryItem(item)">编辑</el-button>
                  <el-button v-if="item.enhancedFrom" link @click="revertGalleryItem(item)">还原</el-button>
                  <el-button link type="danger" @click="removeGalleryItem(item)">移除</el-button>
                </div>
                <span v-if="item.status === 'uploading' || item.enhancing" class="gi-spin" />
                <span v-else-if="item.status === 'done'" class="gi-ok"><el-icon><Check /></el-icon></span>
                <span v-else-if="item.adjusted" class="gi-flag">已调色</span>
              </div>
              <div class="gallery-add" @click.stop="pickGallery">+ 添加</div>
            </div>
          </div>
          <div v-if="gallery.length" class="gallery-ops">
            <el-popover v-model:visible="recommendOpen" placement="top" :width="260" trigger="manual">
              <div class="rec-pop">
                <p class="rec-pop-title">
                  当前分类：<b>{{ currentCategoryName || '未选择' }}</b>
                </p>
                <p class="rec-pop-rec">
                  推荐预设：<b>{{ recommendPreset.label }}</b>
                  <span class="muted">{{ recommendPreset.reason }}</span>
                </p>
                <div class="rec-pop-list">
                  <button
                    v-for="p in presets"
                    :key="p.key"
                    type="button"
                    class="rec-pop-btn"
                    :class="{ active: p.key === recommendPreset.key }"
                    @click="applyPresetToAll(p)"
                  >
                    <span class="dot" :style="{ background: p.color }" />{{ p.label }}
                  </button>
                </div>
              </div>
              <template #reference>
                <el-button link type="primary" @click="recommendOpen = !recommendOpen">
                  按品类推荐
                </el-button>
              </template>
            </el-popover>
            <el-button link type="primary" @click="applyAllAdjust">统一调色</el-button>
            <el-button link type="primary" :loading="galleryUploading" @click="uploadGallery">
              上传全部（{{ gallery.filter((g) => g.status !== 'done').length }}）
            </el-button>
            <el-button link @click="clearGallery">清空</el-button>
            <span class="muted">已上传 {{ gallery.filter((g) => g.status === 'done').length }} 张，保存商品时一并提交</span>
          </div>
            <input
              ref="galleryInput"
              type="file"
              accept="image/jpeg,image/png,image/webp,application/pdf"
              multiple
              hidden
              @change="onGalleryChange"
            />
            <p class="img-req img-req-gallery"><span class="req-badge">上传要求</span> JPG / PNG / WebP / <b>PDF</b>，单张 ≤5MB；<b>图片</b>每张短边 ≥600px（建议 ≥800×800），低于门槛会被自动跳过；<b>PDF</b> 以文档形式展示，不进入裁剪编辑器，支持统一调色后批量上传</p>
          </el-form-item>
        <el-form-item label="详情">
          <el-input v-model="form.description" type="textarea" :rows="3" />
        </el-form-item>
        <!-- D3 品质可视化：质检报告上传后展示在商品详情页「品质溯源」卡片，支撑「看得见的新鲜」 -->
        <el-form-item label="质检报告">
          <div class="report-upload">
            <el-image
              v-if="form.qualityReportUrl && !isPdf(form.qualityReportUrl)"
              :src="withImageVersion(form.qualityReportUrl)"
              :preview-src-list="[withImageVersion(form.qualityReportUrl)]"
              fit="cover"
              class="report-thumb"
            />
            <a
              v-else-if="form.qualityReportUrl"
              :href="form.qualityReportUrl"
              target="_blank"
              class="report-pdf-link"
            >
              <span class="pdf-badge">PDF</span> 预览质检报告
            </a>
            <el-button v-if="form.qualityReportUrl" link type="danger" @click="form.qualityReportUrl = ''">
              移除
            </el-button>
            <el-button v-else type="primary" plain size="small" :loading="reportUploading" @click="$refs.reportInput.click()">
              上传报告（图片 / PDF）
            </el-button>
            <input
              ref="reportInput"
              type="file"
              accept="image/jpeg,image/png,image/webp,application/pdf"
              hidden
              @change="onReportChange"
            />
            <el-input
              v-if="form.qualityReportUrl"
              v-model="form.qualityReportName"
              placeholder="报告名称，如：2026-10 批次农残检测报告"
              maxlength="120"
              style="margin-top: 8px; width: 100%"
            />
          </div>
          <p class="img-req report-req">
            <span class="req-badge">上传要求</span>
            JPG / PNG / WebP / <b>PDF</b>，单张 <b>≤5MB</b>；图片或 PDF 检测报告均可直接上传，上传后展示在商品详情「品质溯源」卡片
          </p>
        </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>

    <!-- P2-C2 轻量规格：规格名/属性/规格价；库存仍由商品共享，不按规格拆分 -->
    <el-dialog v-model="specDialogVisible" :title="`规格管理 · ${specProduct?.name || ''}`" width="760px">
      <div class="spec-head">
        <span class="spec-head-tip">规格只承载名称、属性与价格；库存仍按商品共享，销量与库存均按商品统计。</span>
        <el-button type="primary" plain @click="startCreateSpec">新增规格</el-button>
      </div>
      <el-table v-loading="specLoading" :data="specRows" size="small" empty-text="暂无规格，当前按商品默认价售卖">
        <el-table-column prop="specName" label="规格名" min-width="110" />
        <el-table-column prop="specAttrs" label="规格属性" min-width="150" show-overflow-tooltip />
        <el-table-column label="标重" width="80">
          <template #default="{ row }">{{ row.specWeight != null ? `${row.specWeight}g` : '--' }}</template>
        </el-table-column>
        <el-table-column label="售价" width="100">
          <template #default="{ row }">¥{{ Number(row.price || 0).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="80">
          <template #default="{ row }">
            <el-tag :type="row.status === 1 ? 'success' : 'info'" size="small" effect="plain">
              {{ row.status === 1 ? '启用' : '停用' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="startEditSpec(row)">编辑</el-button>
            <el-button link type="danger" @click="removeSpec(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <el-form v-if="specFormVisible" :model="specForm" label-width="90px" class="spec-form">
        <el-row :gutter="12">
          <el-col :span="12">
            <el-form-item label="规格名" required>
              <el-input v-model="specForm.specName" maxlength="40" placeholder="如：5斤装 / 大果" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="规格属性">
              <el-input v-model="specForm.specAttrs" maxlength="200" placeholder="如：净重2500g；果径75-80mm" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="8">
            <el-form-item label="售价" required>
              <el-input-number v-model="specForm.price" :min="0.01" :precision="2" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="划线价">
              <el-input-number v-model="specForm.originalPrice" :min="0" :precision="2" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="标重(g)">
              <el-input-number v-model="specForm.specWeight" :min="0" :step="1" style="width: 100%" />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="12">
          <el-col :span="8">
            <el-form-item label="排序">
              <el-input-number v-model="specForm.sort" :min="0" :step="1" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="状态">
              <el-select v-model="specForm.status" style="width: 100%">
                <el-option label="启用" :value="1" />
                <el-option label="停用" :value="0" />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="8" class="spec-form-actions">
            <el-button @click="cancelSpecForm">取消</el-button>
            <el-button type="primary" :loading="specSaving" @click="saveSpec">保存</el-button>
          </el-col>
        </el-row>
      </el-form>

      <template #footer>
        <el-button @click="specDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 商品图片编辑器：1:1 裁剪 + 生鲜预设 + 精细调色 + 锐化，WYSIWYG 后压缩上传 -->
    <ImageEditorDialog
      v-model="editorVisible"
      :file="editorFile"
      :initial="editorInitial"
      @confirm="onEditorConfirm"
    />
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, watch, nextTick } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  merchantProducts,
  createProduct,
  updateProduct,
  setProductStatus,
  deleteProduct,
  productSpecs,
  createProductSpec,
  updateProductSpec,
  deleteProductSpec,
  merchantSetFulfillmentMode
} from '@/api/merchant'
import { categoryTree } from '@/api/category'
import { exportCsv } from '@/utils/exportCsv'
import { isImageRef, withImageVersion, PRODUCT_PLACEHOLDER } from '@/utils/productImage'
import { uploadImage, uploadReport, removeImageBackground, enhanceProductImage } from '@/api/upload'
import { loadImage, renderToBlob, ADJ_PRESETS, DEFAULT_ADJUSTMENTS } from '@/utils/imageProcess'
import ImageEditorDialog from '@/components/ImageEditorDialog.vue'
import { scrollToResult } from '@/utils/scrollToResult'
import { humanError } from '@/utils/error'

const rows = ref([])
const loading = ref(false)
const errorText = ref('')
const total = ref(0)
const page = ref(1)
const size = ref(10)
const keyword = ref('')
const statusFilter = ref('')

/** 图片质量巡检跳转：高亮并滚动到指定商品 */
const route = useRoute()
const tableRef = ref(null)
const highlightId = ref(null)

// P2-C2 轻量规格管理：规格只改价格/名称/属性，库存仍在商品编辑里维护
const specDialogVisible = ref(false)
const specProduct = ref(null)
const specRows = ref([])
const specLoading = ref(false)
const specSaving = ref(false)
const specFormVisible = ref(false)
const specEditingId = ref(null)
const specForm = reactive({
  specName: '',
  specAttrs: '',
  specWeight: null,
  price: null,
  originalPrice: null,
  sort: 0,
  status: 1
})

function rowClassName({ row }) {
  return row.id === highlightId.value ? 'ia-hl-row' : ''
}

async function applyHighlight() {
  const id = route.query.highlight
  if (id == null) {
    highlightId.value = null
    return
  }
  highlightId.value = Number(id)
  // 清空筛选并放大单页容量，确保目标商品一定在列表内、不被分页藏起来
  keyword.value = ''
  statusFilter.value = ''
  page.value = 1
  size.value = 500
  await load()
  await nextTick()
  const el = tableRef.value?.$el
  if (!el) return
  const rowsEls = el.querySelectorAll('.ia-hl-row')
  if (!rowsEls.length) return
  rowsEls[0].scrollIntoView({ behavior: 'smooth', block: 'center' })
  rowsEls.forEach((r) => {
    r.classList.add('ia-hl-flash')
    setTimeout(() => r.classList.remove('ia-hl-flash'), 2200)
  })
}

/** 手动查询/筛选：退出巡检高亮态，恢复常规分页，并滚动到商品表 */
function manualLoad() {
  highlightId.value = null
  page.value = 1
  size.value = 10
  load({ scroll: true })
}

/** 导出当前筛选条件下的本店商品（Excel 可直接打开） */
async function doExport() {
  const res = await merchantProducts({
    keyword: keyword.value,
    status: statusFilter.value,
    page: 1,
    size: 500
  })
  const n = exportCsv(
    '本店商品',
    [
      { prop: 'id', label: 'ID' },
      { prop: 'name', label: '商品名' },
      { prop: 'categoryName', label: '分类' },
      { prop: 'price', label: '售价' },
      { prop: 'stock', label: '库存' },
      { prop: 'alertThreshold', label: '预警阈值' },
      { prop: 'sales', label: '销量' },
      { prop: (r) => (r.status === 1 ? '上架' : '下架'), label: '状态' },
      { prop: 'freshnessLevel', label: '新鲜度' },
      { prop: 'expiryDate', label: '到期日' }
    ],
    res.data?.records || []
  )
  ElMessage.success(`已导出 ${n} 条`)
}

const categories = ref([])
const dialogVisible = ref(false)
const editing = ref(false)
const saving = ref(false)
const editingId = ref(null)

/* ---------- 商品图片编辑器（裁剪 + 调色） ---------- */
const fileInput = ref(null)
const galleryInput = ref(null)
const dragover = ref(false)
const galleryDragover = ref(false)
const editorVisible = ref(false)
const editorFile = ref(null)
const editorInitial = ref(null)
/** 编辑器目标：'main' 主图 | gallery item 对象 | 'gallery-all' 统一调色 */
let editorTarget = null

function triggerPick() {
  fileInput.value?.click()
}

function validateImageFile(file) {
  if (!/^image\/(jpeg|png|webp)$/.test(file.type)) {
    ElMessage.warning(`「${file.name}」不是 JPG / PNG / WebP 格式，已跳过`)
    return false
  }
  if (file.size > 5 * 1024 * 1024) {
    ElMessage.warning(`「${file.name}」超过 5MB，已跳过`)
    return false
  }
  return true
}

const MIN_IMAGE_SIDE = 600

function readImageSize(file) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file)
    const img = new Image()
    img.onload = () => {
      URL.revokeObjectURL(url)
      resolve({ width: img.naturalWidth, height: img.naturalHeight })
    }
    img.onerror = () => {
      URL.revokeObjectURL(url)
      reject(new Error('decode failed'))
    }
    img.src = url
  })
}

/** 主图/图集硬校验：短边 < 600 的图放大后会糊，直接拒绝 */
async function validateImageSize(file) {
  let size
  try {
    size = await readImageSize(file)
  } catch {
    ElMessage.warning(`「${file.name}」无法解析图片内容，已跳过`)
    return false
  }
  if (size.width < MIN_IMAGE_SIDE || size.height < MIN_IMAGE_SIDE) {
    ElMessage.warning(
      `「${file.name}」尺寸 ${size.width}×${size.height}，短边需不小于 ${MIN_IMAGE_SIDE}px，已跳过`
    )
    return false
  }
  return true
}

async function onDrop(e) {
  dragover.value = false
  const f = e.dataTransfer?.files?.[0]
  if (!f) return
  // PDF 主图：直接上传，不进裁剪编辑器
  if (f.type === 'application/pdf') {
    await uploadMainPdf(f)
    return
  }
  if (f && validateImageFile(f) && (await validateImageSize(f))) {
    editorTarget = 'main'
    editorFile.value = f
    editorInitial.value = null
    editorVisible.value = true
  }
}

async function onFileChange(e) {
  const f = e.target.files?.[0]
  e.target.value = '' // 允许再次选择同一文件
  if (!f) return
  // PDF 主图：直接上传，不进裁剪编辑器
  if (f.type === 'application/pdf') {
    await uploadMainPdf(f)
    return
  }
  if (f && validateImageFile(f) && (await validateImageSize(f))) {
    editorTarget = 'main'
    editorFile.value = f
    editorInitial.value = null
    editorVisible.value = true
  }
}

/** 主图 PDF：原样上传（/upload/report），不走裁剪编辑器 */
async function uploadMainPdf(file) {
  if (mainUploading.value) return
  mainUploading.value = true
  try {
    form.mainImage = await uploadReport(file)
    mainEnhancedFrom.value = ''
    ElMessage.success('主图（PDF）已上传')
  } catch {
    // 请求层已统一提示，这里仅收尾
  } finally {
    mainUploading.value = false
  }
}

// ===== D3 质检报告上传：直接上传（不走裁剪编辑器，保留报告原貌） =====
const reportUploading = ref(false)
// 主图若选 PDF：直接上传（不走裁剪编辑器）
const mainUploading = ref(false)

async function onReportChange(e) {
  const f = e.target.files?.[0]
  e.target.value = ''
  if (!f) return
  if (!validateReportFile(f)) return
  reportUploading.value = true
  try {
    form.qualityReportUrl = await uploadReport(f)
    ElMessage.success('质检报告已上传')
  } finally {
    reportUploading.value = false
  }
}

/** 质检报告：图片或 PDF 均可，单张 ≤5MB（后端 /upload/report 原样存储，不裁剪成 1:1） */
function validateReportFile(file) {
  const okType = /^image\/(jpeg|png|webp)$/.test(file.type) || file.type === 'application/pdf'
  if (!okType) {
    ElMessage.warning(`「${file.name}」不是 JPG / PNG / WebP / PDF 格式，已跳过`)
    return false
  }
  if (file.size > 5 * 1024 * 1024) {
    ElMessage.warning(`「${file.name}」超过 5MB，已跳过`)
    return false
  }
  return true
}

/** 判断质检报告是否为 PDF（按访问路径后缀，避免依赖 Content-Type） */
function isPdf(url) {
  return /\.pdf$/i.test(url || '')
}

/** 主图 → 不超过 1600px、4.5MB 的 PNG（抠图接口限 ≤4096px / 5MB，且只收带透明通道的 PNG） */
async function toMattedPng(blob) {
  const url = URL.createObjectURL(blob)
  try {
    const img = await loadImage(url)
    const maxSide = Math.max(img.width, img.height)
    const caps = [...new Set([Math.min(1600, maxSide), 1200, 900, 700].filter((c) => c <= maxSide))]
    for (const cap of caps) {
      const scale = Math.min(1, cap / maxSide)
      const w = Math.max(1, Math.round(img.width * scale))
      const h = Math.max(1, Math.round(img.height * scale))
      const canvas = document.createElement('canvas')
      canvas.width = w
      canvas.height = h
      canvas.getContext('2d').drawImage(img, 0, 0, w, h)
      const out = await new Promise((resolve) => canvas.toBlob(resolve, 'image/png'))
      if (out && out.size <= 4.5 * 1024 * 1024) return out
    }
    return null
  } finally {
    URL.revokeObjectURL(url)
  }
}

/** AI 去背景：当前主图转 PNG 后调后端抠图，回写透明底 PNG 路径（点「保存」后生效） */
const bgRemoving = ref(false)
async function removeMainBg() {
  if (!isImageRef(form.mainImage) || isPdf(form.mainImage) || bgRemoving.value) return
  bgRemoving.value = true
  const localFail = (message) => Object.assign(new Error(message), { local: true })
  try {
    const resp = await fetch(form.mainImage)
    if (!resp.ok) throw localFail('主图读取失败，请重新上传后再试')
    const png = await toMattedPng(await resp.blob())
    if (!png) throw localFail('主图过大，请换一张更小的图再试')
    form.mainImage = await removeImageBackground(png)
    mainEnhancedFrom.value = '' // 换了新图，之前的「还原修图」备份失效
    ElMessage.success('已去除背景，点击「保存」生效')
  } catch (e) {
    // 接口失败已由请求层统一提示（如「图片解析失败」），这里只补本地读取/转码的提示
    if (e && e.local) ElMessage.error(e.message)
  } finally {
    bgRemoving.value = false
  }
}

/* ---------- 一键修图（主图 / 图集单张，结果只回填表单，点保存才入库） ---------- */
const mainEnhancing = ref(false)
/** 修图前的原图路径；有值时展示「还原修图」 */
const mainEnhancedFrom = ref('')

function isBlobUrl(url) {
  return typeof url === 'string' && url.startsWith('blob:')
}

/** 把已上传/本地预览图取回 File，供 enhance 以 multipart 上传 */
async function imageFileFromUrl(url, baseName = 'image') {
  let blob
  try {
    const resp = await fetch(url)
    if (!resp.ok) throw new Error('read failed')
    blob = await resp.blob()
  } catch {
    throw Object.assign(new Error('图片读取失败，请重新上传后再试'), { local: true })
  }
  const type = blob.type || 'image/jpeg'
  const ext = type === 'image/png' ? 'png' : type === 'image/webp' ? 'webp' : 'jpg'
  return new File([blob], `${baseName}.${ext}`, { type })
}

/** 统一修图失败文案：明确原因，并强调原图未被改动 */
function enhanceFailText(e, fallback = '修图失败，请稍后重试') {
  const raw = e?.local ? e.message : e?.bizMessage || e?.message || ''
  const reason = raw && !/Network Error|status code|timeout of/i.test(raw) ? `${fallback}：${raw}` : fallback
  return `${reason}（原图未受影响）`
}

async function enhanceMainImage() {
  if (mainEnhancing.value || !isImageRef(form.mainImage) || isPdf(form.mainImage)) return
  mainEnhancing.value = true
  const original = form.mainImage
  try {
    const file = await imageFileFromUrl(original, 'main')
    const r = await enhanceProductImage(file, { category: currentCategoryName.value })
    if (!r || !r.mainImage) throw new Error('接口未返回修图结果')
    if (!mainEnhancedFrom.value) mainEnhancedFrom.value = original
    form.mainImage = r.mainImage
    ElMessage.success(
      `已生成修图结果（${((r.elapsedMs || 0) / 1000).toFixed(1)}s），点「保存」生效；可点「还原修图」回到原图`
    )
  } catch (e) {
    ElMessage.error(enhanceFailText(e))
  } finally {
    mainEnhancing.value = false
  }
}

function revertMainImage() {
  if (!mainEnhancedFrom.value) return
  form.mainImage = mainEnhancedFrom.value
  mainEnhancedFrom.value = ''
  ElMessage.info('已还原为原图，尚未保存')
}

function clearMainImage() {
  form.mainImage = ''
  mainEnhancedFrom.value = ''
}

/** 图集单张修图：待上传图与已上传图都支持；成功后就地替换预览并标记已上传 */
async function enhanceGalleryItem(item) {
  if (!item || item.isPdf || item.enhancing || item.status === 'uploading') return
  item.enhancing = true
  try {
    const file = item.file || (await imageFileFromUrl(item.path || item.url, `gallery-${item.id}`))
    const r = await enhanceProductImage(file, { category: currentCategoryName.value })
    if (!r || !r.mainImage) throw new Error('接口未返回修图结果')
    if (!item.enhancedFrom) {
      item.enhancedFrom = { url: item.url, path: item.path, status: item.status, file: item.file }
    }
    item.url = r.mainImage
    item.path = r.mainImage
    item.file = null
    item.status = 'done'
    item.adjusted = false
    syncImagesField()
    const idx = gallery.value.indexOf(item) + 1
    ElMessage.success(`第 ${idx} 张已修图（${((r.elapsedMs || 0) / 1000).toFixed(1)}s），点「保存」生效`)
  } catch (e) {
    ElMessage.error(enhanceFailText(e))
  } finally {
    item.enhancing = false
  }
}

function revertGalleryItem(item) {
  if (!item?.enhancedFrom) return
  const prev = item.enhancedFrom
  item.url = prev.url
  item.path = prev.path
  item.status = prev.status
  item.file = prev.file
  item.enhancedFrom = null
  syncImagesField()
  ElMessage.info('已还原该图为原图，尚未保存')
}

/** 编辑器确认：主图立即上传回写；图集项仅记录参数（批量上传时统一渲染，避免重复上传产生孤儿文件） */
async function onEditorConfirm({ blob, adjustments, crop }) {
  if (editorTarget === 'main') {
    try {
      const file = new File([blob], 'product.webp', { type: blob.type })
      form.mainImage = await uploadImage(file)
      mainEnhancedFrom.value = ''
      ElMessage.success('主图已更新')
      editorVisible.value = false
    } catch (e) {
      // 上传失败已由请求层统一提示，这里仅收尾编辑态，避免重复弹窗
      editorVisible.value = false
    }
    return
  }
  if (editorTarget === 'gallery-all') {
    // 统一调色：参数应用到全部待上传项（裁剪保持各自居中/单独调整的结果）
    let n = 0
    gallery.value.forEach((g) => {
      if (g.status !== 'done') {
        g.adjustments = { ...adjustments }
        g.adjusted = true
        n += 1
      }
    })
    ElMessage.success(`调色参数已应用到 ${n} 张图片，点击「上传全部」生效`)
    editorVisible.value = false
    return
  }
  if (editorTarget && typeof editorTarget === 'object') {
    editorTarget.adjustments = { ...adjustments }
    editorTarget.crop = { ...crop }
    editorTarget.adjusted = true
    ElMessage.success('已记住该图的调色参数，批量上传时生效')
    editorVisible.value = false
  }
}

/* ---------- 图集批量上传 ---------- */
let gallerySeq = 0
const gallery = ref([])
const galleryUploading = ref(false)

function makeGalleryItem(file) {
  gallerySeq += 1
  return {
    id: gallerySeq,
    file,
    url: URL.createObjectURL(file),
    img: null,
    adjustments: null,
    crop: { scale: 1, x: 0, y: 0 },
    adjusted: false,
    status: 'pending',
    path: '',
    isPdf: false
  }
}

function pickGallery() {
  galleryInput.value?.click()
}

async function addGalleryFiles(fileList) {
  const files = Array.from(fileList || [])
  if (!files.length) return
  let added = 0
  for (const f of files) {
    // PDF：原样入列（上传时走 /upload/report），不校验尺寸、不进裁剪编辑器
    if (f.type === 'application/pdf') {
      const item = makeGalleryItem(f)
      item.isPdf = true
      gallery.value.push(item)
      added += 1
      continue
    }
    if (!validateImageFile(f)) continue
    if (!(await validateImageSize(f))) continue
    const item = makeGalleryItem(f)
    gallery.value.push(item)
    // 预加载图片，上传时直接渲染，避免重复解码
    loadImage(item.url)
      .then((img) => {
        item.img = img
      })
      .catch(() => {})
    added += 1
  }
  if (added) ElMessage.success(`已添加 ${added} 个文件（图片可统一调色后批量上传，PDF 直接上传）`)
}

function onGalleryChange(e) {
  addGalleryFiles(e.target.files)
  e.target.value = ''
}

function onGalleryDrop(e) {
  galleryDragover.value = false
  addGalleryFiles(e.dataTransfer?.files)
}

function editGalleryItem(item) {
  if (item.isPdf) {
    ElMessage.info('PDF 文档不支持裁剪调色')
    return
  }
  if (item.status === 'done') {
    ElMessage.info('已上传的图片不可再次编辑')
    return
  }
  editorTarget = item
  editorFile.value = item.file
  editorInitial.value = { adjustments: item.adjustments, crop: item.crop }
  editorVisible.value = true
}

function releaseBlobUrl(url) {
  if (isBlobUrl(url)) URL.revokeObjectURL(url)
}

function removeGalleryItem(item) {
  const i = gallery.value.indexOf(item)
  if (i > -1) {
    releaseBlobUrl(item.url)
    if (item.enhancedFrom && item.enhancedFrom.url !== item.url) releaseBlobUrl(item.enhancedFrom.url)
    gallery.value.splice(i, 1)
  }
}

function clearGallery() {
  gallery.value.forEach((g) => {
    releaseBlobUrl(g.url)
    if (g.enhancedFrom && g.enhancedFrom.url !== g.url) releaseBlobUrl(g.enhancedFrom.url)
  })
  gallery.value = []
}

/** 统一调色：以第一张待上传图为样本打开编辑器，确认后应用到全部 */
function applyAllAdjust() {
  const first = gallery.value.find((g) => g.status !== 'done' && !g.isPdf)
  if (!first) {
    ElMessage.info('没有待处理的图片（PDF 不支持调色）')
    return
  }
  editorTarget = 'gallery-all'
  editorFile.value = first.file
  editorInitial.value = { adjustments: first.adjustments, crop: first.crop }
  editorVisible.value = true
}

/* ---------- 品类预设智能推荐 ---------- */
const presets = ADJ_PRESETS
const recommendOpen = ref(false)

const currentCategoryName = computed(() => {
  const c = categories.value.find((x) => x.id === form.categoryId)
  return c ? c.name : ''
})

/**
 * 分类名 → 生鲜预设（关键词命中优先，覆盖自定义分类名）
 * 视觉逻辑：水产/冷冻→清爽（洁净冷链）；肉禽→厚味（质感浓烈）；
 * 烘焙/乳品→暖阳（食欲暖调）；蔬果→鲜亮（鲜活色泽）
 */
const recommendPreset = computed(() => {
  const name = currentCategoryName.value
  const hit = (kw) => kw.some((k) => name.includes(k))
  if (hit(['水产', '海鲜', '鱼', '虾', '蟹', '贝', '冷冻', '速冻', '冰'])) {
    return { ...presets.find((p) => p.key === 'cool'), reason: '洁净冷链感' }
  }
  if (hit(['肉', '禽', '蛋', '牛', '羊', '猪', '鸡', '鸭', '腊', '熏'])) {
    return { ...presets.find((p) => p.key === 'rich'), reason: '突出肉质质感' }
  }
  if (hit(['烘焙', '乳', '奶', '面包', '蛋糕', '面点', '熟食', '烧', '烤'])) {
    return { ...presets.find((p) => p.key === 'warm'), reason: '增进食欲暖调' }
  }
  if (hit(['水果', '蔬', '菜', '豆', '果', '草', '莓', '瓜'])) {
    return { ...presets.find((p) => p.key === 'vivid'), reason: '突出鲜活色泽' }
  }
  return { ...presets.find((p) => p.key === 'vivid'), reason: '生鲜默认·鲜活色泽' }
})

/** 把预设参数应用到全部待上传图（保留各自裁剪，仅套用调色） */
function applyPresetToAll(preset) {
  const pending = gallery.value.filter((g) => g.status !== 'done' && !g.isPdf)
  if (!pending.length) {
    ElMessage.info('没有待处理的图片（PDF 不支持调色）')
    recommendOpen.value = false
    return
  }
  pending.forEach((g) => {
    g.adjustments = { ...DEFAULT_ADJUSTMENTS, ...preset.adj }
    g.adjusted = true
  })
  ElMessage.success(`已对 ${pending.length} 张图片应用「${preset.label}」预设`)
  recommendOpen.value = false
}

/** 批量上传：逐张渲染（居中裁剪 + 各自调色参数）→ 上传 → 收集路径 */
async function uploadGallery() {
  const pending = gallery.value.filter((g) => g.status !== 'done')
  if (!pending.length) {
    ElMessage.info('没有待上传的图片')
    return
  }
  galleryUploading.value = true
  let ok = 0
  try {
    for (const item of pending) {
      // PDF：原样上传（/upload/report），跳过图片渲染
      if (item.isPdf) {
        item.status = 'uploading'
        try {
          item.path = await uploadReport(item.file)
          item.status = 'done'
          ok += 1
        } catch (e) {
          item.status = 'pending'
          break
        }
        continue
      }
      if (!item.img) {
        try {
          item.img = await loadImage(item.url)
        } catch {
          ElMessage.error(`「${item.file?.name || '图片'}」加载失败，已跳过`)
          continue
        }
      }
      item.status = 'uploading'
      try {
        const blob = await renderToBlob(item.img, item.crop, item.adjustments)
        const file = new File([blob], 'gallery.webp', { type: blob.type })
        item.path = await uploadImage(file)
        item.status = 'done'
        ok += 1
      } catch (e) {
        item.status = 'pending'
        break
      }
    }
    if (ok) {
      ElMessage.success(`已上传 ${ok} 张图集图片`)
      // 回填图集字段（已有远程图 + 新上传图，逗号分隔）
      syncImagesField()
    }
  } finally {
    galleryUploading.value = false
  }
}

/** gallery → form.images（逗号分隔字符串，与后端 Product.images 约定一致） */
function syncImagesField() {
  form.images = gallery.value
    .map((g) => g.path)
    .filter(Boolean)
    .join(',')
}

/** 编辑商品时：把已有图集（逗号分隔路径）装载为远程项 */
function seedGallery(imagesStr) {
  clearGallery()
  if (!imagesStr) return
  String(imagesStr)
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
    .forEach((path) => {
      gallerySeq += 1
      gallery.value.push({
        id: gallerySeq,
        file: null,
        url: path,
        img: null,
        adjustments: null,
        crop: { scale: 1, x: 0, y: 0 },
        adjusted: false,
        status: 'done',
        kind: 'remote',
        path,
        isPdf: isPdf(path)
      })
    })
}


const form = reactive({
  name: '',
  subtitle: '',
  categoryId: null,
  price: 1,
  originalPrice: null,
  stock: 0,
  alertThreshold: 10,
  unit: '份',
  originPlace: '',
  specWeight: null,
  weightTolerance: null,
  shelfLifeDays: null,
  productionDate: '',
  expiryDate: '',
  freshnessLevel: 'FRESH',
  coldChainRequired: 0,
  description: '',
  mainImage: '',
  images: '',
  qualityReportUrl: '',
  qualityReportName: '',
  servingTag: null})

async function load({ scroll = false } = {}) {
  loading.value = true
  errorText.value = ''
  try {
    const res = await merchantProducts({
      keyword: keyword.value,
      status: statusFilter.value,
      page: page.value,
      size: size.value
    })
    rows.value = res.data?.records || []
    total.value = res.data?.total || 0
  } catch (e) {
    errorText.value = humanError(e, '商品列表加载失败，请稍后重试')
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
  // 仅用户主动查询/筛选时滚动到商品表
  if (scroll) await scrollToResult(tableRef)
}

function resetForm() {
  Object.assign(form, {
    name: '',
    subtitle: '',
    categoryId: null,
    price: 1,
    originalPrice: null,
    stock: 0,
    alertThreshold: 10,
    unit: '份',
    originPlace: '',
    specWeight: null,
    weightTolerance: null,
    shelfLifeDays: null,
    productionDate: '',
    expiryDate: '',
    freshnessLevel: 'FRESH',
    coldChainRequired: 0,
    description: '',
    mainImage: '',
    images: '',
    qualityReportUrl: '',
    qualityReportName: '',
    servingTag: null
  })
  mainEnhancedFrom.value = ''
  clearGallery()
}

function openCreate() {
  editing.value = false
  editingId.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(row) {
  editing.value = true
  editingId.value = row.id
  Object.assign(form, {
    name: row.name,
    subtitle: row.subtitle,
    categoryId: row.categoryId,
    price: row.price,
    originalPrice: row.originalPrice,
    stock: row.stock,
    alertThreshold: row.alertThreshold,
    unit: row.unit,
    originPlace: row.originPlace,
    specWeight: row.specWeight,
    weightTolerance: row.weightTolerance,
    shelfLifeDays: row.shelfLifeDays,
    productionDate: row.productionDate,
    expiryDate: row.expiryDate,
    freshnessLevel: row.freshnessLevel,
    coldChainRequired: row.coldChainRequired,
    description: row.description,
    mainImage: row.mainImage,
    images: row.images,
    qualityReportUrl: row.qualityReportUrl || '',
    qualityReportName: row.qualityReportName || '',
    servingTag: row.servingTag || null
  })
  mainEnhancedFrom.value = ''
  seedGallery(row.images)
  dialogVisible.value = true
}

async function save() {
  if (!form.name) return ElMessage.warning('请输入商品名称')
  if (!form.categoryId) return ElMessage.warning('请选择分类')
  const pendingCount = gallery.value.filter((g) => g.status !== 'done').length
  if (pendingCount) {
    return ElMessage.warning(`还有 ${pendingCount} 张图集图片未上传，请先点击「上传全部」`)
  }
  syncImagesField() // 保存前把图集队列同步为逗号分隔路径
  saving.value = true
  try {
    const payload = { ...form }
    if (editing.value) await updateProduct(editingId.value, payload)
    else await createProduct(payload)
    ElMessage.success('商品已保存')
    dialogVisible.value = false
    load()
  } finally {
    saving.value = false
  }
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  await setProductStatus(row.id, next)
  ElMessage.success(next === 1 ? '已上架' : '已下架')
  load()
}

/** P0-1 切换履约模式：直发（零库存现采现发）↔ 持库（本地现货/半小时达） */
async function toggleFulfillmentMode(row) {
  const toDropship = row.fulfillmentMode !== 'DROPSHIP'
  try {
    await ElMessageBox.confirm(
      toDropship
        ? `确认把「${row.name}」切换为产地直发？切换后该商品下单将跳过门店仓库存、自动向供应商下发采购单，且不支持半小时达。`
        : `确认把「${row.name}」切换回门店现货（店仓）？切换后恢复本地现货发货与半小时达资格。`,
      '切换履约模式',
      { type: 'warning' }
    )
  } catch (e) {
    return // 用户取消
  }
  await merchantSetFulfillmentMode(row.id, toDropship ? 'DROPSHIP' : 'HOLD')
  ElMessage.success(toDropship ? '已切换为产地直发' : '已切换为门店现货（店仓）')
  load()
}

async function remove(row) {
  await ElMessageBox.confirm(`确认删除商品「${row.name}」？`, '提示', { type: 'warning' })
  await deleteProduct(row.id)
  ElMessage.success('已删除')
  load()
}

async function openSpecs(row) {
  specProduct.value = row
  specDialogVisible.value = true
  specFormVisible.value = false
  await loadSpecs()
}

async function loadSpecs() {
  if (!specProduct.value) return
  specLoading.value = true
  try {
    const res = await productSpecs(specProduct.value.id)
    specRows.value = res.data || []
  } finally {
    specLoading.value = false
  }
}

function resetSpecForm() {
  Object.assign(specForm, {
    specName: '',
    specAttrs: '',
    specWeight: null,
    price: null,
    originalPrice: null,
    sort: 0,
    status: 1
  })
}

function startCreateSpec() {
  specEditingId.value = null
  resetSpecForm()
  specFormVisible.value = true
}

function startEditSpec(row) {
  specEditingId.value = row.id
  Object.assign(specForm, {
    specName: row.specName || '',
    specAttrs: row.specAttrs || '',
    specWeight: row.specWeight,
    price: Number(row.price || 0),
    originalPrice: row.originalPrice != null ? Number(row.originalPrice) : null,
    sort: row.sort || 0,
    status: row.status === 0 ? 0 : 1
  })
  specFormVisible.value = true
}

function cancelSpecForm() {
  specFormVisible.value = false
  specEditingId.value = null
}

async function saveSpec() {
  if (!specForm.specName || !specForm.specName.trim()) return ElMessage.warning('请输入规格名')
  if (!specForm.price || Number(specForm.price) <= 0) return ElMessage.warning('请输入大于 0 的规格售价')
  specSaving.value = true
  try {
    const payload = {
      specName: specForm.specName.trim(),
      specAttrs: specForm.specAttrs || null,
      specWeight: specForm.specWeight,
      price: specForm.price,
      originalPrice: specForm.originalPrice,
      sort: specForm.sort || 0,
      status: specForm.status
    }
    if (specEditingId.value) await updateProductSpec(specEditingId.value, payload)
    else await createProductSpec(specProduct.value.id, payload)
    ElMessage.success('规格已保存')
    specFormVisible.value = false
    specEditingId.value = null
    await loadSpecs()
  } finally {
    specSaving.value = false
  }
}

async function removeSpec(row) {
  await ElMessageBox.confirm(
    `确认删除规格「${row.specName}」？历史订单已保留规格快照，不受影响。`,
    '删除规格',
    { type: 'warning' }
  )
  await deleteProductSpec(row.id)
  ElMessage.success('规格已删除')
  await loadSpecs()
}

onMounted(async () => {
  // 分类树与商品列表互不依赖：分类接口失败时列表仍应渲染，否则整页永空
  try {
    const res = await categoryTree()
    categories.value = res.data || []
  } catch (e) {
    console.warn('[merchant/Products] 分类树加载失败', e)
    categories.value = []
  }
  await load()
  // 从图片质量巡检跳转过来时，高亮并滚动到目标商品
  await applyHighlight()
})

// 在已挂载的商品页之间再次跳转（如连续点不同问题项）也触发高亮
watch(
  () => route.query.highlight,
  () => applyHighlight()
)
</script>

<style scoped>
/* 整页撑满主内容区：表格吃掉剩余高度内部滚动，分页常驻底部可见 */
.merchant-products {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}
.merchant-products > .el-card {
  flex: 1;
  min-height: 320px;
  display: flex;
  flex-direction: column;
}
.merchant-products > .el-card :deep(.el-card__body) {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.merchant-products > .el-card :deep(.el-card__body) > * {
  flex: none;
}
.merchant-products > .el-card :deep(.el-card__body) > .table-grow {
  flex: 1;
  min-height: 0;
}
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
}
.filters {
  display: flex;
  gap: 10px;
}
.result-alert {
  margin-bottom: 10px;
}
/* 移动端：筛选栏换行，输入框占满整行 */
@media (max-width: 560px) {
  .filters {
    flex-wrap: wrap;
  }
  .filters > * {
    flex: 1 1 45%;
    min-width: 0;
  }
  .filters > *:first-child {
    flex-basis: 100%;
  }
}
.prod-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}
.prod-img {
  width: 48px;
  height: 48px;
  object-fit: cover;
  border-radius: 6px;
  display: block;
}
.prod-img--ph {
  object-fit: contain;
  background: var(--bg-hover);
}
.img-upload-block {
  display: flex;
  align-items: flex-start;
  gap: 16px;
}
.img-upload-tips {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.9;
  padding-top: 4px;
}
/* D3 质检报告上传 */
.report-upload {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  width: 100%;
}
.report-thumb {
  width: 64px;
  height: 64px;
  border-radius: 6px;
  cursor: pointer;
}
.report-pdf-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: 6px;
  background: #f1f5f9;
  color: var(--brand-green, #18a058);
  font-weight: 600;
  text-decoration: none;
  border: 1px solid #e2e8f0;
}
.report-pdf-link:hover {
  background: #e8f5ee;
}
.pdf-badge {
  display: inline-block;
  padding: 0 6px;
  border-radius: 4px;
  background: #ef4444;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 1.6;
}
/* 主图 tile 内的 PDF 占位（不进裁剪编辑器，显示为可预览的文档徽标） */
.tile-pdf {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  width: 100%;
  height: 100%;
  background: #f3f4f6;
}
.tile-pdf-link {
  font-size: 12px;
  color: #c2410c;
  text-decoration: none;
  font-weight: 600;
}
.tile-pdf-link:hover {
  text-decoration: underline;
}
/* 图集内的 PDF 占位 */
.gi-pdf {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  width: 100%;
  height: 100%;
  padding: 4px;
  background: #f3f4f6;
  text-align: center;
}
.gi-pdf-link {
  font-size: 11px;
  color: #c2410c;
  text-decoration: none;
  word-break: break-all;
  line-height: 1.3;
}
.gi-pdf-link:hover {
  text-decoration: underline;
}
.img-upload-tips p {
  margin: 0;
}
.img-upload-tips b {
  color: var(--brand-green);
}
/* 上传硬性要求：常驻提示，与「建议」区分（琥珀色徽标） */
.img-req {
  color: var(--text-2);
  font-weight: 500;
  line-height: 1.75;
}
.img-req b {
  color: #d97706;
}
.req-badge {
  display: inline-block;
  vertical-align: middle;
  margin-right: 6px;
  padding: 1px 7px;
  border-radius: 4px;
  background: #fff7ed;
  border: 1px solid #fed7aa;
  color: #c2410c;
  font-size: 11px;
  font-weight: 600;
  line-height: 1.6;
}
.img-req-gallery {
  margin: 8px 0 0;
}
.report-req {
  margin: 8px 0 0;
  max-width: 520px;
}
.prod-name {
  font-weight: 600;
}
.prod-sub {
  color: var(--text-4);
  font-size: var(--fs-xs);
}
/* 品类推荐弹层 */
.rec-pop-title {
  margin: 0 0 6px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.rec-pop-rec {
  margin: 0 0 10px;
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.rec-pop-rec b {
  color: var(--brand-green);
}
.rec-pop-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.rec-pop-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  border: 1px solid var(--border-1);
  background: var(--bg-card);
  border-radius: 999px;
  padding: 4px 12px;
  font-size: var(--fs-xs);
  color: var(--text-2);
  cursor: pointer;
}
.rec-pop-btn .dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.rec-pop-btn:hover {
  border-color: var(--brand-green);
}
.rec-pop-btn.active {
  border-color: var(--brand-green);
  background: var(--bg-hover);
  color: var(--brand-green);
  font-weight: 600;
}
/* 图片质量巡检跳转：目标商品高亮 + 闪动提示 */
.merchant-products :deep(.el-table__row.ia-hl-row) {
  box-shadow: inset 4px 0 0 var(--brand-green, #18a058);
}
.merchant-products :deep(.el-table__row.ia-hl-row > td) {
  background-color: #e9f8ef !important;
}
@keyframes iaHlFlash {
  0% {
    background-color: #fff3bf;
  }
  100% {
    background-color: #e9f8ef;
  }
}
.merchant-products :deep(.el-table__row.ia-hl-flash > td) {
  animation: iaHlFlash 0.7s ease-in-out 3 !important;
}

/* P2-C2 轻量规格管理弹窗 */
.spec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}
.spec-head-tip {
  font-size: 12px;
  color: var(--text-3, #8a9099);
  line-height: 1.5;
}
.spec-form {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed var(--line-soft, #eceff3);
}
.spec-form-actions {
  display: flex;
  justify-content: flex-end;
  align-items: flex-start;
  padding-top: 2px;
}
</style>
