<template>
  <div class="profile-page page-container">
    <div class="page-head">
      <span class="page-title">个人中心</span>
    </div>

    <el-empty v-if="!userStore.isLoggedIn" description="登录后查看个人中心">
      <el-button type="primary" @click="$router.push('/login')">去登录</el-button>
    </el-empty>

    <template v-else>
      <!-- 用户信息卡 -->
      <el-card class="custom-card profile-card">
        <div class="profile-head">
          <el-avatar :size="64" :src="userStore.userInfo?.avatar">
            {{ (userStore.userInfo?.nickname || 'U').charAt(0) }}
          </el-avatar>
          <div class="profile-meta">
            <div class="profile-name">
              {{ userStore.userInfo?.nickname || '用户' }}
              <el-tag size="small" round :type="roleTagType">{{ roleText }}</el-tag>
            </div>
            <div class="profile-sub">账号：{{ userStore.userInfo?.username }}</div>
          </div>
          <div class="profile-quick">
            <div class="pq-item">
              <b>{{ addresses.length }}</b>
              <span>收货地址</span>
            </div>
            <div class="pq-item">
              <b>{{ claimable.length }}</b>
              <span>可领优惠券</span>
            </div>
            <div class="pq-item">
              <b>{{ memberData?.points ?? '—' }}</b>
              <span>积分</span>
            </div>
          </div>
        </div>
      </el-card>

      <!-- 常用功能 -->
      <el-card class="custom-card">
        <h3 class="section-title">常用功能</h3>
        <div class="entry-grid">
          <div class="entry-item" @click="$router.push('/orders')">
            <span class="entry-icon"><el-icon :size="20"><Tickets /></el-icon></span>
            <span class="entry-label">我的订单</span>
          </div>
          <div class="entry-item" @click="$router.push('/cart')">
            <span class="entry-icon"><el-icon :size="20"><ShoppingCart /></el-icon></span>
            <span class="entry-label">购物车</span>
          </div>
          <div class="entry-item" @click="$router.push('/products')">
            <span class="entry-icon"><el-icon :size="20"><Apple /></el-icon></span>
            <span class="entry-label">继续购物</span>
          </div>
          <div class="entry-item" @click="$router.push('/promotion?type=seckill')">
            <span class="entry-icon"><el-icon :size="20"><AlarmClock /></el-icon></span>
            <span class="entry-label">限时秒杀</span>
          </div>
          <div class="entry-item" @click="$router.push('/invoices')">
            <span class="entry-icon"><el-icon :size="20"><Document /></el-icon></span>
            <span class="entry-label">我的发票</span>
          </div>
          <div v-if="userStore.role === 'MERCHANT'" class="entry-item" @click="$router.push('/merchant/dashboard')">
            <span class="entry-icon"><el-icon :size="20"><Shop /></el-icon></span>
            <span class="entry-label">商家中心</span>
          </div>
          <div v-if="userStore.role === 'ADMIN'" class="entry-item" @click="$router.push('/admin/dashboard')">
            <span class="entry-icon"><el-icon :size="20"><Setting /></el-icon></span>
            <span class="entry-label">管理后台</span>
          </div>
        </div>
      </el-card>

      <!-- 会员中心：品牌会员卡 -->
      <el-tabs v-model="profileTab" class="profile-tabs">
        <el-tab-pane label="会员与优惠券" name="benefits">
      <section class="member-card" v-if="memberData">
        <div class="mc-main">
          <div class="mc-tier">
            <span class="mc-tier-badge">{{ memberData.levelName }}</span>
            <span class="mc-rate" v-if="memberRateLabel">全场会员价 {{ memberRateLabel }}</span>
          </div>
          <div class="mc-title">
            {{ userStore.userInfo?.nickname || '鲜达会员' }}
            <span class="mc-brand">FRESH MEMBER</span>
          </div>
          <div class="mc-progress" v-if="memberData.gapToNext != null">
            <div class="mc-bar">
              <span :style="{ width: growthPercent + '%' }" />
            </div>
            <div class="mc-tip">
              <span>成长值 {{ memberData.growth }} / {{ memberData.nextGrowthMin }}</span>
              <span>再获 {{ memberData.gapToNext }} 成长值升级{{ memberData.nextLevelName }}<template v-if="nextBenefitLabel">（{{ nextBenefitLabel }}）</template></span>
            </div>
          </div>
          <div class="mc-progress" v-else>
            <div class="mc-tip"><span>已是最高等级会员，尊享全部权益</span></div>
          </div>
          <!-- 会员日 + 复购价值（复购留存抓手显性化 6b/6c） -->
          <div class="mc-memberday" v-if="memberData.memberDayLabel">
            <span class="md-badge" :class="{ today: memberData.isMemberDay }">
              {{ memberData.isMemberDay ? '今天会员日' : '会员日 ' + memberData.memberDayLabel }}
            </span>
            <span class="md-benefit">{{ memberData.memberDayBenefit }}</span>
            <span class="md-next" v-if="!memberData.isMemberDay">距会员日还有 {{ memberData.daysToMemberDay }} 天</span>
          </div>
          <div class="mc-repurchase" v-if="memberData.myRepurchase">
            <span class="rp-text">
              你近 {{ memberData.myRepurchase.windowDays }} 天复购
              <b>{{ memberData.myRepurchase.count }}</b> 次<template v-if="memberData.myRepurchase.showPlatformAvg">
                ；全平台会员平均 {{ memberData.myRepurchase.memberAvg }} 次</template
              >
            </span>
          </div>
        </div>
        <div class="mc-stats">
          <!-- D5 权益透明：已省金额一页清（会员折扣 + 券抵扣，后端聚合） -->
          <div class="mc-stat" v-if="memberData.totalSaved != null && Number(memberData.totalSaved) > 0">
            <b>¥{{ memberData.totalSaved }}</b>
            <span>累计已省</span>
          </div>
          <div class="mc-stat" v-if="memberData.savedThisYear != null && Number(memberData.savedThisYear) > 0">
            <b>¥{{ memberData.savedThisYear }}</b>
            <span>本年已省</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.points }}</b>
            <span>积分</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.growth }}</b>
            <span>成长值</span>
          </div>
          <div class="mc-stat">
            <b>{{ memberData.pointsRate }}</b>
            <span>积分倍率</span>
          </div>
        </div>
        <div class="mc-actions">
          <el-button size="small" round type="primary" :disabled="checkinState.checkedToday" @click="doCheckin">
            {{ checkinState.checkedToday ? `已签到 · 连签 ${checkinState.streak} 天` : '每日签到 +5 积分' }}
          </el-button>
          <el-button size="small" round @click="openCard">会员卡</el-button>
          <el-button size="small" round @click="openPoints">积分明细</el-button>
          <el-button size="small" round @click="openPaySettings">支付方式</el-button>
          <el-button size="small" round @click="$router.push('/scan')">扫码购</el-button>
          <el-button size="small" round @click="openGreen">绿色账本</el-button>
          <el-button size="small" round @click="openInvite">邀请有礼</el-button>
          <el-button size="small" round @click="openCardKey">兑换卡密</el-button>
        </div>
        <i class="mc-ring mc-ring-1" aria-hidden="true" />
        <i class="mc-ring mc-ring-2" aria-hidden="true" />
      </section>

      <!-- 优惠券（领券中心 + 我的券包） -->
      <el-card class="custom-card coupon-panel">
        <div class="section-head">
          <h3 class="section-title">优惠券</h3>
          <div class="head-actions">
            <span class="coupon-count">可领 {{ claimable.length }} · 券包 {{ myUnused.length }}</span>
            <el-button size="small" text @click="loadCoupons">刷新</el-button>
          </div>
        </div>
        <div v-loading="couponLoading">
          <div class="coupon-sub"><i class="sub-dot" />领券中心</div>
          <div v-if="!claimable.length" class="coupon-empty">暂无可领取的优惠券</div>
          <div class="coupon-grid">
            <div
              v-for="c in claimable"
              :key="c.id"
              class="ticket"
              :class="{ exhausted: c.claimableLeft <= 0 && c.claimedByMe < c.perLimit, claimed: c.claimedByMe >= c.perLimit, locked: c.levelLocked }"
            >
              <span v-if="c.levelLocked" class="tk-lock">◆ {{ levelName(c.memberLevelId) }}专享</span>
              <div class="tk-amount">
                <b>{{ couponFace(c) }}</b>
                <span>{{ couponCond(c) }}</span>
              </div>
              <div class="tk-body">
                <div class="tk-name">{{ c.name }}<span v-if="c.templateCode && c.templateCode.startsWith('NEW')" class="tk-newbie">新人专享</span></div>
                <div class="tk-note">
                  {{ couponNote(c) }}
                </div>
              </div>
              <div class="tk-action">
                <el-button
                  size="small"
                  type="primary"
                  round
                  :disabled="c.claimableLeft <= 0 || c.levelLocked"
                  :loading="claimingId === c.id"
                  @click="onClaim(c)"
                >
                  {{ c.levelLocked ? `${levelName(c.memberLevelId)}可领` : c.claimedByMe >= c.perLimit ? '已领取' : c.claimableLeft <= 0 ? '已领完' : '领取' }}
                </el-button>
              </div>
            </div>
          </div>

          <div class="coupon-sub"><i class="sub-dot" />我的券包<em>{{ myUnused.length }}</em></div>
          <div v-if="!myUnused.length" class="coupon-empty">暂无可用券，去领取吧</div>
          <div class="coupon-grid">
            <div v-for="c in myUnused" :key="'u' + c.id" class="ticket mine">
              <div class="tk-amount">
                <b>{{ couponFace(c) }}</b>
                <span>{{ couponCond(c) }}</span>
              </div>
              <div class="tk-body">
                <div class="tk-name">{{ c.name }}<span v-if="(c.name || '').includes('新人')" class="tk-newbie">新人专享</span></div>
                <div class="tk-note">
                  <span class="tk-flag">待使用</span>
                  <span>有效期至 {{ (c.expireAt || '').slice(0, 10) }}</span>
                </div>
              </div>
            </div>
          </div>
        </div>
      </el-card>

        </el-tab-pane>
        <el-tab-pane label="收货地址" name="address">
      <!-- 收货地址 -->
      <el-card class="custom-card addr-section">
        <div class="section-head">
          <h3 class="section-title">收货地址</h3>
          <el-button type="primary" size="small" @click="onAddAddress">新增收货地址</el-button>
        </div>
        <div v-loading="addressLoading">
          <el-empty v-if="!addressLoading && !addresses.length" description="还没有收货地址，下单前请先添加" :image-size="60">
            <el-button type="primary" size="small" @click="onAddAddress">新增收货地址</el-button>
          </el-empty>

          <div v-for="addr in addresses" :key="addr.id" class="addr-item" :class="{ active: addr.isDefault === 1 }">
            <div class="addr-main">
          <div class="addr-line">
              <span class="addr-receiver">{{ addr.receiver }}</span>
              <span class="addr-phone">{{ maskPhone(addr.phone) }}</span>
                <el-tag v-if="addr.isDefault === 1" type="success" size="small" round>默认</el-tag>
                <el-tag v-if="addr.inColdZone === 1" type="primary" size="small" round effect="plain">冷链区</el-tag>
              </div>
              <div class="addr-detail">{{ fullAddress(addr) }}</div>
              <div v-if="addr.latitude != null && addr.longitude != null" class="addr-geo-tag">
                定位 {{ Number(addr.latitude).toFixed(4) }}, {{ Number(addr.longitude).toFixed(4) }}
                · 该地址参与就近派单与配送半径校验
              </div>
              <div v-else-if="addr.unlocatable === 1" class="addr-geo-tag is-no">
                未定位 · 已申请人工可配送豁免（待人工确认配送范围）
              </div>
            </div>
            <div class="addr-actions">
              <el-button v-if="addr.isDefault !== 1" size="small" text @click="onSetDefault(addr)">设为默认</el-button>
              <el-button size="small" text @click="onEditAddress(addr)">编辑</el-button>
              <el-button size="small" text type="danger" @click="onRemoveAddress(addr)">删除</el-button>
            </div>
          </div>
        </div>
      </el-card>

        </el-tab-pane>
        <el-tab-pane label="账号与安全" name="account">
      <!-- 手机绑定 -->
      <el-card class="custom-card">
        <h3 class="section-title">手机绑定</h3>
        <div class="bind-row">
          <span class="bind-phone">
            当前绑定：{{ userStore.userInfo?.phone ? maskPhone(userStore.userInfo.phone) : '未绑定手机号' }}
          </span>
          <el-button size="small" type="primary" plain @click="openBindDialog">
            {{ userStore.userInfo?.phone ? '更换手机号' : '绑定手机号' }}
          </el-button>
        </div>
        <p class="bind-hint">绑定后可用于验证码登录与找回密码；每个手机号仅可绑定一个账号</p>
      </el-card>

      <!-- 邮箱绑定 -->
      <el-card v-if="emailEnabled" class="custom-card">
        <h3 class="section-title">邮箱绑定</h3>
        <div class="bind-row">
          <span class="bind-phone">
            当前绑定：{{ userStore.userInfo?.email ? maskEmail(userStore.userInfo.email) : '未绑定邮箱' }}
          </span>
          <el-button size="small" type="primary" plain @click="openEmailBindDialog">
            {{ userStore.userInfo?.email ? '更换邮箱' : '绑定邮箱' }}
          </el-button>
        </div>
        <p class="bind-hint">支持 QQ / 163 / Gmail / Outlook / 企业邮箱；绑定后可用邮箱验证码登录</p>
      </el-card>

      <!-- 修改密码 -->
      <el-card class="custom-card">
        <h3 class="section-title">登录密码</h3>
        <p class="change-phone">验证码将发送至：{{ userStore.userInfo?.phone ? maskPhone(userStore.userInfo.phone) : '（未绑定手机号，请先在上方绑定）' }}</p>
        <p class="change-phone">设置密码后，即可用「手机号或用户名 + 密码」登录，无须每次输入短信验证码。</p>
        <div class="change-row">
          <el-input v-model="changeForm.code" placeholder="验证码" maxlength="6" clearable />
          <el-button :disabled="changeCountdown > 0" @click="sendChangeCode">
            {{ changeCountdown > 0 ? changeCountdown + 's' : '获取验证码' }}
          </el-button>
        </div>
        <el-input
          v-model="changeForm.newPassword"
          placeholder="新密码（6-20 位）"
          type="password"
          show-password
          maxlength="20"
          class="change-pwd-input"
        />
        <el-button type="primary" :loading="changing" @click="onChangePassword">确认修改</el-button>
      </el-card>

      <!-- 账号操作 -->
      <el-card class="custom-card">
        <h3 class="section-title">账号</h3>
        <p class="change-phone">登录用户名：{{ userStore.userInfo?.username || '—' }}（手机号验证码注册的账号，可直接用手机号 + 密码登录）</p>
        <div class="account-actions">
          <el-button type="danger" plain @click="onLogout">退出登录</el-button>
          <el-button type="danger" plain @click="onDeactivate">注销账号</el-button>
        </div>
      </el-card>

        </el-tab-pane>
      </el-tabs>

      <!-- 新增/编辑地址弹窗 -->
      <el-dialog
        v-model="addressDialogVisible"
        :title="editingAddressId ? '编辑收货地址' : '新增收货地址'"
        width="460px"
      >
        <el-form ref="addressFormRef" :model="addressForm" :rules="addressRules" label-width="90px">
          <el-form-item label="收货人" prop="receiver">
            <el-input v-model="addressForm.receiver" maxlength="20" />
          </el-form-item>
          <el-form-item label="电话" prop="phone">
            <el-input v-model="addressForm.phone" maxlength="11" />
          </el-form-item>
          <el-form-item label="所在地区" prop="province" required>
            <div class="region-row">
              <el-select
                v-model="addressForm.province"
                placeholder="省"
                filterable
                allow-create
                default-first-option
                style="flex: 1.2"
              >
                <el-option v-for="p in PROVINCES" :key="p" :label="p" :value="p" />
              </el-select>
              <el-select
                v-model="addressForm.city"
                placeholder="市"
                filterable
                allow-create
                default-first-option
                style="flex: 1"
              >
                <el-option v-for="c in cityOptions" :key="c" :label="c" :value="c" />
              </el-select>
              <el-select
                v-model="addressForm.district"
                placeholder="区/县"
                filterable
                allow-create
                default-first-option
                style="flex: 1"
              >
                <el-option v-for="d in districtOptions" :key="d" :label="d" :value="d" />
              </el-select>
            </div>
          </el-form-item>
          <el-form-item label="详细地址" prop="detail">
            <el-input v-model="addressForm.detail" type="textarea" :rows="2" maxlength="100" />
          </el-form-item>
          <el-form-item label="冷链配送">
            <span class="cold-hint" :class="coldInfo.covered ? 'is-ok' : 'is-no'">
              {{ coldText }}
            </span>
          </el-form-item>
          <el-form-item label="默认地址">
            <el-checkbox v-model="addressForm.isDefault" :true-label="1" :false-label="0"
              >设为默认收货地址</el-checkbox
            >
          </el-form-item>
          <el-form-item label="定位坐标">
            <div class="addr-geo-row">
              <el-input v-model="addressForm.latitude" placeholder="纬度，如 30.6586" clearable />
              <el-input v-model="addressForm.longitude" placeholder="经度，如 104.0650" clearable />
            </div>
            <el-button
              link
              type="primary"
              :loading="geocoding"
              style="padding: 0; margin-top: 6px"
              @click="onAutoLocate"
              >根据地址自动定位</el-button
            >
            <p class="addr-geo-hint">
              必填（硬卡）。保存地址须已获取经纬度：可点「根据地址自动定位」由高德解析，系统也会按省市区+详细地址自动地理编码；
              若高德暂无法解析该区域，请勾选下方「无法定位·申请人工豁免」改由人工确认配送范围。
            </p>
            <el-checkbox
              v-model="addressForm.unlocatable"
              :true-label="1"
              :false-label="0"
              style="margin-top: 6px"
              >无法定位 · 申请人工可配送豁免（交由人工确认配送范围）</el-checkbox
            >
          </el-form-item>
        </el-form>
        <template #footer>
          <el-button @click="addressDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="savingAddress" @click="onSaveAddress">保存</el-button>
        </template>
      </el-dialog>

      <!-- 绑定/更换手机号弹窗 -->
      <el-dialog v-model="bindDialogVisible" :title="bindTitle" width="420px">
        <el-form label-width="80px">
          <el-form-item label="新手机号">
            <el-input v-model="bindForm.phone" maxlength="11" placeholder="请输入 11 位手机号" clearable />
          </el-form-item>
          <el-form-item label="验证码">
            <div class="dialog-code-row">
              <el-input v-model="bindForm.code" maxlength="6" placeholder="短信验证码" clearable />
              <el-button :disabled="bindCountdown > 0" @click="sendBindCode">
                {{ bindCountdown > 0 ? bindCountdown + 's' : '发送验证码' }}
              </el-button>
            </div>
          </el-form-item>
        </el-form>
        <p class="bind-hint">验证码将发送到上方新手机号；演示模式直接回显验证码</p>
        <template #footer>
          <el-button @click="bindDialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="binding" @click="onBindPhone">确认绑定</el-button>
        </template>
      </el-dialog>

      <!-- 绑定/更换邮箱弹窗 -->
      <el-dialog v-model="emailBindVisible" :title="emailBindTitle" width="420px">
        <el-form label-width="80px">
          <el-form-item label="新邮箱">
            <el-input v-model="emailBindForm.email" placeholder="请输入邮箱" clearable />
          </el-form-item>
          <el-form-item label="验证码">
            <div class="dialog-code-row">
              <el-input v-model="emailBindForm.code" maxlength="6" placeholder="邮箱验证码" clearable />
              <el-button :disabled="emailBindCountdown > 0" @click="sendEmailBindCode">
                {{ emailBindCountdown > 0 ? emailBindCountdown + 's' : '发送验证码' }}
              </el-button>
            </div>
          </el-form-item>
        </el-form>
        <p class="bind-hint">验证码将发送到上方新邮箱；支持任意邮箱域，绑定后可用于邮箱验证码登录</p>
        <template #footer>
          <el-button @click="emailBindVisible = false">取消</el-button>
          <el-button type="primary" :loading="emailBinding" @click="onBindEmail">确认绑定</el-button>
        </template>
      </el-dialog>

      <!-- 电子会员卡（门店核销码） -->
      <el-dialog v-model="cardVisible" title="电子会员卡" width="420px">
        <div v-loading="cardLoading" class="mcard">
          <div class="mcard-top">
            <span class="mcard-brand">鲜达生鲜 · 会员卡</span>
            <el-tag size="small" effect="dark" round>{{ cardInfo?.levelName || '会员' }}</el-tag>
          </div>
          <div class="mcard-no">{{ cardInfo?.memberNo }}</div>
          <div class="mcard-barcode" aria-label="会员条码">
            <span
              v-for="(w, i) in barcodeBars"
              :key="i"
              class="mcard-bar"
              :class="{ thin: w <= 1 }"
              :style="{ width: w + 'px' }"
            ></span>
          </div>
          <div class="mcard-barcode-num">{{ cardInfo?.memberNo }}</div>
          <div class="mcard-meta">
            会籍有效期至 {{ cardInfo?.validUntil }} · {{ cardInfo?.statusText || '' }}
          </div>
          <div class="mcard-benefits">
            会员价 {{ cardRateLabel }} · 积分 {{ cardInfo?.pointsRate || 1 }} 倍 · 当前积分
            {{ cardInfo?.points ?? 0 }}
          </div>
        </div>
        <template #footer><el-button @click="cardVisible = false">关闭</el-button></template>
      </el-dialog>

      <!-- 邀请有礼（拉新裂变） -->
      <el-dialog v-model="inviteVisible" title="邀请有礼" width="460px">
        <div v-loading="inviteLoading" class="invite-body">
          <div class="invite-code-box">
            <span class="invite-code">{{ inviteData?.code || '——' }}</span>
            <el-button size="small" round @click="copyInviteCode">复制邀请码</el-button>
          </div>
          <div class="invite-reward">{{ inviteData?.rewardText }}</div>
          <div class="invite-stats">
            <div class="green-stat"><b>{{ inviteData?.invitedCount ?? 0 }}</b><span>已邀请好友</span></div>
            <div class="green-stat"><b>{{ inviteData?.pointsEarned ?? 0 }}</b><span>累计获得积分</span></div>
          </div>
          <div class="invite-tips">
            · 好友注册时填写邀请码，完成首单支付后奖励到账<br />
            · 每位好友仅可绑定一次，双方各得 {{ inviteData?.rewardPoints ?? 50 }} 积分
          </div>
        </div>
        <template #footer><el-button @click="inviteVisible = false">关闭</el-button></template>
      </el-dialog>

      <!-- 卡密兑换（会员激活码 / 积分卡 / 专享券卡） -->
      <el-dialog v-model="cardKeyVisible" title="兑换卡密" width="480px">
        <div class="cardkey-body">
          <div class="cardkey-input">
            <el-input
              v-model="cardKeyCode"
              placeholder="卡密，如 VIP-3H9K-M2Q4-7XRJ-8TNP"
              maxlength="24"
              clearable
              @keyup.enter="onRedeemCardKey"
            />
            <el-button type="primary" :loading="cardKeySubmitting" @click="onRedeemCardKey">兑换</el-button>
          </div>
          <div class="cardkey-hint">不分大小写、短横线可省略；每张卡密仅能兑换一次，兑换后权益立即到账。</div>
          <el-alert
            v-if="cardKeyResult"
            :title="cardKeyResult.text"
            type="success"
            show-icon
            :closable="false"
          />
          <div class="coupon-sub"><i class="sub-dot" />我的兑换记录<em>{{ cardKeyList.length }}</em></div>
          <div v-loading="cardKeyLoading">
            <div v-if="!cardKeyList.length" class="coupon-empty">还没有兑换记录</div>
            <div v-for="r in cardKeyList" :key="r.id" class="cardkey-row">
              <span class="cardkey-code">{{ r.code }}</span>
              <span class="cardkey-batch">{{ r.batchName || '卡密' }}</span>
              <span class="cardkey-time">{{ String(r.redeemedAt || '').replace('T', ' ').slice(0, 19) }}</span>
            </div>
          </div>
        </div>
        <template #footer><el-button @click="cardKeyVisible = false">关闭</el-button></template>
      </el-dialog>

      <!-- 绿色账本（惜食减碳贡献） -->
      <el-dialog v-model="greenVisible" title="绿色账本" width="540px">
        <div v-loading="greenLoading">
          <div v-if="greenData" class="green-totals">
            <div class="green-stat"><b>{{ greenData.totals.itemsCount }}</b><span>件临期好物</span></div>
            <div class="green-stat"><b>{{ greenData.totals.weightKg }}kg</b><span>减少浪费</span></div>
            <div class="green-stat"><b>{{ greenData.totals.co2Kg }}kg</b><span>估算减碳</span></div>
            <div class="green-stat"><b>{{ greenData.totals.points }}</b><span>绿色积分</span></div>
          </div>
          <div class="green-caliber">{{ greenData?.caliber }}</div>
          <div v-if="!greenData?.records?.length" class="points-empty">还没有惜食记录：购买临期折扣商品即可累计减碳贡献</div>
          <div v-for="g in greenData?.records || []" :key="g.orderNo" class="green-row">
            <div class="green-main">
              <span class="green-order">订单 {{ g.orderNo }}</span>
              <span class="green-meta">{{ g.itemsCount }} 件 · 约 {{ g.weightKg }}kg · 减碳 {{ g.co2Kg }}kg</span>
            </div>
            <div class="green-right">
              <span class="points-delta plus">+{{ g.points }}</span>
              <span class="points-time">{{ g.createdAt }}</span>
            </div>
          </div>
          <div class="green-link">
            <el-button text type="primary" @click="$router.push('/blind-box')">去惜食盲盒看看 ›</el-button>
          </div>
        </div>
        <template #footer><el-button @click="greenVisible = false">关闭</el-button></template>
      </el-dialog>

      <!-- 积分明细（流水按时间倒序，余额逐笔回显） -->
      <el-dialog v-model="pointsVisible" title="积分明细" width="520px">
        <div class="points-head">当前积分 <b>{{ memberData?.points ?? 0 }}</b></div>
        <div v-loading="pointsLoading" class="points-list">
          <div v-if="!pointsRecords.length && !pointsLoading" class="points-empty">暂无积分流水</div>
          <div v-for="p in pointsRecords" :key="p.id" class="points-row">
            <div class="points-main">
              <span class="points-type">{{ p.changeTypeText }}</span>
              <span class="points-remark">{{ p.remark }}</span>
            </div>
            <div class="points-right">
              <span :class="['points-delta', p.points >= 0 ? 'plus' : 'minus']"
                >{{ p.points >= 0 ? '+' : '' }}{{ p.points }}</span
              >
              <span class="points-balance">余额 {{ p.balance }}</span>
              <span class="points-time">{{ p.createdAt }}</span>
            </div>
          </div>
        </div>
        <el-pagination
          v-if="pointsTotal > pointsSize"
          layout="prev, pager, next"
          :total="pointsTotal"
          :page-size="pointsSize"
          :current-page="pointsPage"
          class="points-pager"
          @current-change="loadPoints"
        />
      </el-dialog>

      <!-- 支付方式（演示口径：偏好存进程内，重启重置） -->
      <el-dialog v-model="payVisible" title="支付方式" width="480px">
        <div v-loading="payLoading">
          <div
            v-for="c in payChannels"
            :key="c.code"
            class="pay-row"
            :class="{ disabled: !c.enabled, active: payForm.channel === c.code }"
            @click="c.enabled && (payForm.channel = c.code)"
          >
            <div class="pay-info">
              <div class="pay-name">
                {{ c.name }}
                <el-tag v-if="!c.enabled" size="small" type="info" effect="plain" round>未开通</el-tag>
              </div>
              <div class="pay-desc">{{ c.desc }}</div>
            </div>
            <span class="pay-check">{{ payForm.channel === c.code ? '✓' : '' }}</span>
          </div>
          <div class="pay-autopay">
            <span>免密支付（演示）</span>
            <el-switch v-model="payForm.autoPay" />
          </div>
          <div class="pay-note">
            偏好仅保存在演示进程内，重启后恢复默认；实际下单按所选渠道，未配置支付宝密钥时自动走演示通道。
          </div>
        </div>
        <template #footer>
          <el-button @click="payVisible = false">取消</el-button>
          <el-button type="primary" :loading="paySaving" @click="savePayPref">保存</el-button>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref, watch } from 'vue'
import { PROVINCES, citiesFor, districtsFor, regionMismatch } from '@/utils/regions'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useUserStore } from '@/stores/user'
import { maskPhone } from '@/utils/phone'
import { isSafeInternalPath } from '@/utils/nav'
import {
  addressList,
  addressAdd,
  addressUpdate,
  addressRemove,
  addressSetDefault,
  coldChainCheck
} from '@/api/address'
import { smsSend, smsChange, bindPhone, deactivateAccount, emailConfig, emailSend, bindEmail } from '@/api/auth'
import { geoGeocode } from '@/api/geo'
import { memberInfo } from '@/api/member'
import { memberPointsLedger, memberCheckin, memberCheckinStatus, memberCard } from '@/api/member'
import { memberGreen } from '@/api/green'
import { memberInvite } from '@/api/invite'
import { cardKeyRedeem, cardKeyRecords } from '@/api/cardkey'
import { paymentChannels, paymentPreferenceSet } from '@/api/payments'
import { couponClaimable, couponClaim, myCoupons } from '@/api/coupon'

const router = useRouter()
const route = useRoute()
const userStore = useUserStore()

// 个人中心模块分层：权益 / 地址 / 账号安全，避免一张长页从头滚到尾
const profileTab = ref('benefits')

const roleText = computed(() => {
  if (userStore.role === 'MERCHANT') return '商家'
  if (userStore.role === 'ADMIN') return '管理员'
  return '消费者'
})

const roleTagType = computed(() => {
  if (userStore.role === 'MERCHANT') return 'warning'
  if (userStore.role === 'ADMIN') return 'danger'
  return 'success'
})

// ===== 会员中心 =====
const memberData = ref(null)

// 积分明细
const pointsVisible = ref(false)
const pointsRecords = ref([])
const pointsLoading = ref(false)
const pointsPage = ref(1)
const pointsSize = 8
const pointsTotal = ref(0)

async function loadPoints(page = 1) {
  pointsPage.value = page
  pointsLoading.value = true
  try {
    const res = await memberPointsLedger({ page, size: pointsSize })
    const data = res.data || {}
    pointsRecords.value = data.records || []
    pointsTotal.value = data.total || 0
  } catch (e) {
    pointsRecords.value = []
    pointsTotal.value = 0
  } finally {
    pointsLoading.value = false
  }
}
function openPoints() {
  pointsVisible.value = true
  loadPoints(1)
}

// 每日签到
const checkinState = reactive({ checkedToday: false, streak: 0, points: 0 })

async function loadCheckin() {
  try {
    const res = await memberCheckinStatus()
    const d = res.data || {}
    checkinState.checkedToday = !!d.checkedToday
    checkinState.streak = d.streak || 0
  } catch (e) {
    // 静默
  }
}
async function doCheckin() {
  try {
    const res = await memberCheckin()
    const d = res.data || {}
    checkinState.checkedToday = true
    checkinState.streak = d.streak || 1
    ElMessage.success(`签到成功：+${d.awarded || 5} 积分（连签 ${checkinState.streak} 天）`)
    if (memberData.value) memberData.value.points = d.points
  } catch (e) {
    // 请求层已提示
  }
}

// 邀请有礼
const inviteVisible = ref(false)
const inviteLoading = ref(false)
const inviteData = ref(null)
async function openInvite() {
  inviteVisible.value = true
  inviteLoading.value = true
  try {
    const res = await memberInvite()
    inviteData.value = res.data || null
  } catch (e) {
    inviteData.value = null
  } finally {
    inviteLoading.value = false
  }
}
async function copyInviteCode() {
  const code = inviteData.value?.code
  if (!code) return
  try {
    await navigator.clipboard.writeText(code)
    ElMessage.success('邀请码已复制')
  } catch (e) {
    ElMessage.info(`邀请码：${code}`)
  }
}

// 卡密兑换（会员激活码）
const cardKeyVisible = ref(false)
const cardKeyLoading = ref(false)
const cardKeySubmitting = ref(false)
const cardKeyCode = ref('')
const cardKeyResult = ref(null)
const cardKeyList = ref([])

async function loadCardKeyRecords() {
  cardKeyLoading.value = true
  try {
    const res = await cardKeyRecords()
    cardKeyList.value = res.data || []
  } catch (e) {
    cardKeyList.value = []
  } finally {
    cardKeyLoading.value = false
  }
}

function openCardKey() {
  cardKeyVisible.value = true
  cardKeyResult.value = null
  loadCardKeyRecords()
}

async function onRedeemCardKey() {
  const code = cardKeyCode.value.trim()
  if (!code) {
    ElMessage.warning('请填写卡密')
    return
  }
  cardKeySubmitting.value = true
  try {
    const res = await cardKeyRedeem(code)
    cardKeyResult.value = res.data || null
    if (cardKeyResult.value) {
      cardKeyCode.value = ''
      ElMessage.success(cardKeyResult.value.text || '兑换成功')
      await loadCardKeyRecords()
      // 兑换会员后刷新会员卡：等级与到期时间随之变化
      await loadMember()
    }
  } catch (e) {
    cardKeyResult.value = null
  } finally {
    cardKeySubmitting.value = false
  }
}

// 绿色账本
const greenVisible = ref(false)
const greenLoading = ref(false)
const greenData = ref(null)
async function openGreen() {
  greenVisible.value = true
  greenLoading.value = true
  try {
    const res = await memberGreen()
    greenData.value = res.data || null
  } catch (e) {
    greenData.value = null
  } finally {
    greenLoading.value = false
  }
}

// 电子会员卡
const cardVisible = ref(false)
const cardLoading = ref(false)
const cardInfo = ref(null)
const cardRateLabel = computed(() => {
  const r = Number(cardInfo.value?.discountRate || 1)
  return r >= 1 ? '无折扣' : (r * 10).toFixed(1).replace(/\.0$/, '') + ' 折'
})
const barcodeBars = computed(() => {
  const no = String(cardInfo.value?.memberNo || '')
  const bars = []
  for (let i = 0; i < no.length; i++) {
    const d = Number(no[i]) || 0
    bars.push(1 + (d % 3))
    bars.push(1)
  }
  return bars
})
async function openCard() {
  cardVisible.value = true
  cardLoading.value = true
  try {
    const res = await memberCard()
    cardInfo.value = res.data || null
  } catch (e) {
    cardInfo.value = null
  } finally {
    cardLoading.value = false
  }
}

// 支付方式（演示口径：偏好存进程内）
const payVisible = ref(false)
const payLoading = ref(false)
const paySaving = ref(false)
const payChannels = ref([])
const payForm = reactive({ channel: '', autoPay: false })

async function openPaySettings() {
  payVisible.value = true
  payLoading.value = true
  try {
    const res = await paymentChannels()
    const data = res.data || {}
    payChannels.value = data.channels || []
    const pref = data.preference || {}
    payForm.channel = pref.channel || (payChannels.value.find((c) => c.enabled) || {}).code || ''
    payForm.autoPay = !!pref.autoPay
  } catch (e) {
    payChannels.value = []
  } finally {
    payLoading.value = false
  }
}
async function savePayPref() {
  paySaving.value = true
  try {
    await paymentPreferenceSet({ channel: payForm.channel, autoPay: payForm.autoPay })
    ElMessage.success('支付方式已保存')
    payVisible.value = false
  } catch (e) {
    // 错误已由请求层提示
  } finally {
    paySaving.value = false
  }
}
const memberRateLabel = computed(() => {
  const r = Number(memberData.value?.discountRate || 1)
  if (r >= 1) return ''
  return (r * 10).toFixed(1).replace(/\.0$/, '') + '折'
})
// 下一档等级权益预览（引导升级）
const nextBenefitLabel = computed(() => {
  const d = memberData.value
  if (!d || d.nextLevelName == null) return ''
  const rate = Number(d.nextDiscountRate || 1)
  const parts = []
  if (rate < 1) parts.push((rate * 10).toFixed(1).replace(/\.0$/, '') + '折')
  parts.push(`积分${Number(d.nextPointsRate || 1)}倍`)
  return parts.join(' · ')
})
const growthPercent = computed(() => {
  if (!memberData.value || memberData.value.gapToNext == null) return 100
  const cur = Number(memberData.value.growth || 0)
  const next = Number(memberData.value.nextGrowthMin || 0)
  if (next <= 0) return 100
  return Math.min(100, Math.round((cur / next) * 100))
})

async function loadMember() {
  try {
    const res = await memberInfo()
    memberData.value = res.data
  } catch (e) {
    memberData.value = null
  }
}

// ===== 优惠券（领券中心 + 我的券包） =====
const claimable = ref([])
const myUnused = ref([])
const couponLoading = ref(false)
const claimingId = ref(null)

// 券卡片说明文案：区分「库存抢光」「已达个人上限」「还可领 N 张」
function couponNote(c) {
  const scopeTip = c.scope === 'PRODUCT' ? '限指定商品' : c.scope === 'CATEGORY' ? '限指定分类' : ''
  const prefix = scopeTip ? `【${scopeTip}】` : ''
  if (c.levelLocked) return `${prefix}升级${levelName(c.memberLevelId)}后可领`
  const soldOut = c.totalCount > 0 && c.totalCount - (c.claimedCount || 0) <= 0
  if (soldOut) return `${prefix}今日已领完`
  if ((c.claimedByMe || 0) >= c.perLimit) return `${prefix}已领 ${c.claimedByMe}/${c.perLimit} 张`
  return `${prefix}还可领 ${c.claimableLeft} 张 · 库存 ${c.totalCount <= 0 ? '充足' : c.totalCount - (c.claimedCount || 0)} 张`
}

// 会员等级名（券专属标签）
function levelName(id) {
  return { 2: '银卡', 3: '金卡' }[Number(id)] || '会员'
}

async function loadCoupons() {
  couponLoading.value = true
  try {
    const [c1, c2] = await Promise.all([couponClaimable(), myCoupons('UNUSED')])
    claimable.value = c1.data || []
    myUnused.value = c2.data || []
  } catch (e) {
    claimable.value = []
    myUnused.value = []
  } finally {
    couponLoading.value = false
  }
}

async function onClaim(c) {
  claimingId.value = c.id
  try {
    await couponClaim(c.id)
    ElMessage.success('领取成功')
    await loadCoupons()
  } catch (e) {
    // 错误由拦截器提示
  } finally {
    claimingId.value = null
  }
}

function couponFace(c) {
  if (c.type === 'DISCOUNT') {
    return (Number(c.discountRate || 1) * 10).toFixed(1).replace(/\.0$/, '') + '折'
  }
  return '¥' + Number(c.amount || 0).toFixed(0)
}
function couponCond(c) {
  const scopeTip = c.scope === 'PRODUCT' ? '限指定商品' : c.scope === 'CATEGORY' ? '限指定分类' : ''
  const prefix = scopeTip ? `【${scopeTip}】` : ''
  if (c.type === 'DISCOUNT') {
    return Number(c.discountCap || 0) > 0 ? `${prefix}最高减¥${Number(c.discountCap).toFixed(0)}` : `${prefix}无门槛`
  }
  return `${prefix}满¥${Number(c.threshold || 0).toFixed(0)}可用`
}

// ===== 收货地址管理 =====
const addresses = ref([])
const addressLoading = ref(false)
const addressDialogVisible = ref(false)
const savingAddress = ref(false)
const geocoding = ref(false)
const editingAddressId = ref(null)
const addressFormRef = ref(null)
const addressForm = reactive({
  receiver: '',
  phone: '',
  province: '',
  city: '',
  district: '',
  detail: '',
  inColdZone: 0,
  isDefault: 0,
  latitude: '',
  longitude: '',
  unlocatable: 0
})
// 省 / 市 / 区联动：市随省变、区随市变，已收录城市之外仍可自由填写
const cityOptions = computed(() => citiesFor(addressForm.province))
const districtOptions = computed(() => districtsFor(addressForm.city))

const regionValidator = (rule, value, cb) => {
  if (!addressForm.province) return cb(new Error('请选择省份'))
  if (!addressForm.city) return cb(new Error('请填写城市'))
  if (!addressForm.district) return cb(new Error('请填写区/县'))
  const mismatch = regionMismatch(addressForm.province, addressForm.city)
  if (mismatch) {
    return cb(new Error(`「${mismatch.city}」不属于「${mismatch.actual}」，省份应为${mismatch.expected}`))
  }
  cb()
}

// 冷链覆盖由系统判定（省 / 市 / 区县对照配送区域表），用户不再自己勾；省与市矛盾时先提示核对
const coldInfo = reactive({ checked: false, covered: false, zoneName: '', reason: '', mismatch: '' })
const coldText = computed(() => {
  if (coldInfo.mismatch) return coldInfo.mismatch
  if (!coldInfo.checked) return '填写城市与区/县后自动判定'
  return coldInfo.covered ? `在冷链配送范围内（${coldInfo.zoneName}）` : `不在冷链配送范围内：${coldInfo.reason}`
})
let coldTimer = null
async function refreshColdChain() {
  clearTimeout(coldTimer)
  coldTimer = setTimeout(async () => {
    const province = (addressForm.province || '').trim()
    const city = (addressForm.city || '').trim()
    const district = (addressForm.district || '').trim()
    if (!city || !district) {
      coldInfo.checked = false
      coldInfo.covered = false
      coldInfo.zoneName = ''
      coldInfo.reason = ''
      coldInfo.mismatch = ''
      addressForm.inColdZone = 0
      return
    }
    const mismatch = regionMismatch(province, city)
    if (mismatch) {
      coldInfo.checked = true
      coldInfo.covered = false
      coldInfo.zoneName = ''
      coldInfo.reason = ''
      coldInfo.mismatch = `所在地区不一致：${mismatch.city}属于${mismatch.expected}，不是${mismatch.actual}`
      addressForm.inColdZone = 0
      return
    }
    coldInfo.mismatch = ''
    try {
      const res = await coldChainCheck(city, district, province)
      const d = res.data || {}
      coldInfo.checked = true
      coldInfo.covered = !!d.covered
      coldInfo.zoneName = d.zoneName || ''
      coldInfo.reason = d.reason || ''
      addressForm.inColdZone = d.covered ? 1 : 0
    } catch (e) {
      coldInfo.checked = false
      addressForm.inColdZone = 0
    }
  }, 250)
}
watch(() => [addressForm.province, addressForm.city, addressForm.district], refreshColdChain)

const addressRules = {
  receiver: [{ required: true, message: '请填写收货人', trigger: 'blur' }],
  phone: [{ required: true, message: '请填写电话', trigger: 'blur' }],
  detail: [{ required: true, message: '请填写详细地址', trigger: 'blur' }],
  // 省/市/区三项必须齐全：以前这三个框没进 rules，红色必填星号是摆设
  province: [{ validator: regionValidator, trigger: 'blur' }]
}

function fullAddress(addr) {
  return [addr.province, addr.city, addr.district, addr.detail].filter(Boolean).join(' ')
}

async function onAutoLocate() {
  const text = fullAddress(addressForm).trim()
  if (!text) {
    ElMessage.warning('请先填写省市区和详细地址')
    return
  }
  geocoding.value = true
  try {
    const res = await geoGeocode(text)
    const d = res.data || {}
    if (d.latitude == null || d.longitude == null) throw new Error('未返回坐标')
    addressForm.latitude = String(d.latitude)
    addressForm.longitude = String(d.longitude)
    ElMessage.success(`已定位：${d.formattedAddress || text}`)
  } catch (e) {
    ElMessage.warning(
      e?.response?.data?.message || e?.message || '定位失败，请手动填写经纬度'
    )
  } finally {
    geocoding.value = false
  }
}

async function loadAddresses() {
  addressLoading.value = true
  try {
    const res = await addressList()
    addresses.value = res.data || []
  } catch (e) {
    addresses.value = []
  } finally {
    addressLoading.value = false
  }
}

function onAddAddress() {
  editingAddressId.value = null
  Object.assign(addressForm, {
    receiver: '',
    phone: '',
    province: '',
    city: '',
    district: '',
    detail: '',
    inColdZone: 0,
    // 首个地址自动勾选默认
    isDefault: addresses.value.length ? 0 : 1,
    latitude: '',
    longitude: '',
    unlocatable: 0
  })
  addressDialogVisible.value = true
}

function onEditAddress(addr) {
  editingAddressId.value = addr.id
  Object.assign(addressForm, {
    receiver: addr.receiver,
    phone: addr.phone,
    province: addr.province || '',
    city: addr.city || '',
    district: addr.district || '',
    detail: addr.detail,
    inColdZone: addr.inColdZone || 0,
    isDefault: addr.isDefault || 0,
    latitude: addr.latitude == null ? '' : String(addr.latitude),
    longitude: addr.longitude == null ? '' : String(addr.longitude),
    unlocatable: addr.unlocatable == null ? 0 : Number(addr.unlocatable)
  })
  addressDialogVisible.value = true
}

async function onSaveAddress() {
  if (!addressFormRef.value) return
  try {
    await addressFormRef.value.validate()
  } catch {
    // 必填项缺失：Element Plus 已把红字标在字段上，这里只需保持弹窗打开
    return
  }
  // 定位硬卡：必须有坐标，或显式勾选「无法定位·申请人工豁免」
  const hasCoord = addressForm.latitude !== '' && addressForm.longitude !== ''
  if (!hasCoord && !Number(addressForm.unlocatable)) {
    ElMessage.warning('请先点「根据地址自动定位」获取坐标，或勾选「无法定位·申请人工豁免」后再保存')
    return
  }
  // 坐标留空时不下发空串：后端按 BigDecimal 解析，空串会撞类型校验
  const payload = {
    ...addressForm,
    latitude: addressForm.latitude === '' ? undefined : Number(addressForm.latitude),
    longitude: addressForm.longitude === '' ? undefined : Number(addressForm.longitude),
    unlocatable: Number(addressForm.unlocatable) || 0
  }
  if (payload.latitude !== undefined && Number.isNaN(payload.latitude)) {
    ElMessage.warning('纬度需填数字，如 30.6586')
    return
  }
  if (payload.longitude !== undefined && Number.isNaN(payload.longitude)) {
    ElMessage.warning('经度需填数字，如 104.0650')
    return
  }
  savingAddress.value = true
  try {
    if (editingAddressId.value) {
      await addressUpdate(editingAddressId.value, payload)
    } else {
      await addressAdd(payload)
    }
    ElMessage.success('地址已保存')
    addressDialogVisible.value = false
    await loadAddresses()
    // 从秒杀/预售跳来添加地址：保存后自动返回活动页，方便继续下单
    if (route.query.addAddress === '1' && route.query.from) {
      const back = String(route.query.from)
      router.replace({ path: '/profile', query: {} })
      if (isSafeInternalPath(back)) {
        ElMessage.success('即将返回原页面继续下单')
        setTimeout(() => router.push(back), 600)
      }
    }
  } finally {
    savingAddress.value = false
  }
}

async function onSetDefault(addr) {
  try {
    await addressSetDefault(addr.id)
  } catch {
    return // 失败文案已由请求拦截器弹出
  }
  ElMessage.success('已设为默认地址')
  await loadAddresses()
}

async function onRemoveAddress(addr) {
  try {
    await ElMessageBox.confirm(`确认删除收货地址「${addr.receiver} ${maskPhone(addr.phone)}」？`, '提示', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await addressRemove(addr.id)
  } catch {
    return // 点「取消」以 reject 结束属正常分支；接口失败文案已由请求拦截器弹出
  }
  ElMessage.success('已删除')
  await loadAddresses()
}

/** 秒杀/预售「去添加」跳入：滚动到地址卡并自动打开新增弹窗 */
async function handleAddressIntent() {
  if (route.query.addAddress !== '1') return
  await nextTick()
  document.querySelector('.addr-section')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  onAddAddress()
}

onMounted(() => {
  if (userStore.isLoggedIn) {
    loadAddresses()
    loadMember()
    loadCheckin()
    loadCoupons()
    handleAddressIntent()
    emailConfig()
      .then((res) => {
        emailEnabled.value = !!res.data.enabled
      })
      .catch(() => {
        emailEnabled.value = false
      })
  }
})

// ===== 修改密码（验证码） =====
const changeForm = reactive({ code: '', newPassword: '' })
const changing = ref(false)
const changeCountdown = ref(0)
let changeTimer = null

async function sendChangeCode() {
  const phone = userStore.userInfo?.phone
  if (!phone) {
    ElMessage.warning('当前账号未绑定手机号，无法发送验证码')
    return
  }
  try {
    const res = await smsSend({ phone, scene: 'CHANGE' })
    ElMessage.success(`验证码已发送（演示）：${res.data.code}`)
    changeCountdown.value = 60
    clearInterval(changeTimer)
    changeTimer = setInterval(() => {
      changeCountdown.value -= 1
      if (changeCountdown.value <= 0) clearInterval(changeTimer)
    }, 1000)
  } catch (e) {
    // 错误由拦截器统一提示
  }
}

async function onChangePassword() {
  if (!changeForm.code) {
    ElMessage.warning('请输入验证码')
    return
  }
  if (!changeForm.newPassword || changeForm.newPassword.length < 6 || changeForm.newPassword.length > 20) {
    ElMessage.warning('新密码长度需为 6-20 位')
    return
  }
  changing.value = true
  try {
    await smsChange({ code: changeForm.code, newPassword: changeForm.newPassword })
    ElMessage.success('密码已修改，请重新登录')
    // 服务端已吊销全部旧令牌（含当前会话），仅需清理本地登录态
    userStore.clearLocal()
    router.push('/login')
  } finally {
    changing.value = false
  }
}

// ===== 绑定/更换手机号 =====
const bindDialogVisible = ref(false)
const binding = ref(false)
const bindCountdown = ref(0)
let bindTimer = null
const bindForm = reactive({ phone: '', code: '' })
const bindTitle = computed(() => (userStore.userInfo?.phone ? '更换手机号' : '绑定手机号'))

function openBindDialog() {
  bindForm.phone = ''
  bindForm.code = ''
  bindDialogVisible.value = true
}

function startBindCountdown() {
  bindCountdown.value = 60
  clearInterval(bindTimer)
  bindTimer = setInterval(() => {
    bindCountdown.value -= 1
    if (bindCountdown.value <= 0) clearInterval(bindTimer)
  }, 1000)
}

async function sendBindCode() {
  if (!/^1[3-9]\d{9}$/.test(bindForm.phone)) {
    ElMessage.warning('请输入正确的 11 位手机号')
    return
  }
  try {
    const res = await smsSend({ phone: bindForm.phone, scene: 'BIND' })
    ElMessage.success(`验证码已发送（演示）：${res.data.code}`)
    startBindCountdown()
  } catch (e) {
    // 错误由拦截器统一提示
  }
}

async function onBindPhone() {
  if (!/^1[3-9]\d{9}$/.test(bindForm.phone)) {
    ElMessage.warning('请输入正确的 11 位手机号')
    return
  }
  if (!bindForm.code) {
    ElMessage.warning('请输入验证码')
    return
  }
  binding.value = true
  try {
    await bindPhone({ phone: bindForm.phone, code: bindForm.code })
    ElMessage.success('手机号绑定成功')
    bindDialogVisible.value = false
    // 刷新本地用户信息（含新手机号）
    await userStore.loadProfile()
  } finally {
    binding.value = false
  }
}

// ===== 绑定/更换邮箱 =====
const emailEnabled = ref(false)
const emailBindVisible = ref(false)
const emailBinding = ref(false)
const emailBindCountdown = ref(0)
let emailBindTimer = null
const emailBindForm = reactive({ email: '', code: '' })
const emailBindTitle = computed(() => (userStore.userInfo?.email ? '更换邮箱' : '绑定邮箱'))
const EMAIL_RE = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/

function maskEmail(email) {
  if (!email) return '***'
  const at = email.indexOf('@')
  return at > 0 ? email.charAt(0) + '***' + email.slice(at) : '***'
}

function openEmailBindDialog() {
  emailBindForm.email = ''
  emailBindForm.code = ''
  emailBindVisible.value = true
}

function startEmailBindCountdown() {
  emailBindCountdown.value = 60
  clearInterval(emailBindTimer)
  emailBindTimer = setInterval(() => {
    emailBindCountdown.value -= 1
    if (emailBindCountdown.value <= 0) clearInterval(emailBindTimer)
  }, 1000)
}

async function sendEmailBindCode() {
  const email = (emailBindForm.email || '').trim()
  if (!EMAIL_RE.test(email)) {
    ElMessage.warning('请输入正确的邮箱')
    return
  }
  try {
    const res = await emailSend({ email, scene: 'BIND' })
    ElMessage.success(`验证码已发送${res.data.code ? `（演示）：${res.data.code}` : ''}`)
    startEmailBindCountdown()
  } catch (e) {
    // 错误由拦截器统一提示
  }
}

async function onBindEmail() {
  const email = (emailBindForm.email || '').trim()
  if (!EMAIL_RE.test(email)) {
    ElMessage.warning('请输入正确的邮箱')
    return
  }
  if (!emailBindForm.code) {
    ElMessage.warning('请输入验证码')
    return
  }
  emailBinding.value = true
  try {
    await bindEmail({ email, code: emailBindForm.code })
    ElMessage.success('邮箱绑定成功')
    emailBindVisible.value = false
    await userStore.loadProfile()
  } finally {
    emailBinding.value = false
  }
}

async function onLogout() {
  await ElMessageBox.confirm('确认退出登录？', '提示', {
    type: 'warning',
    confirmButtonText: '退出',
    cancelButtonText: '取消'
  })
  await userStore.logout()
  router.push('/login')
}

/**
 * 注销账号（P3-4，个保法「删除权」）：密码二次确认，后端还会校验无进行中订单。
 * 成功后账号不可恢复——手机号释放、用户名匿名化、积分清零、全部令牌吊销。
 */
async function onDeactivate() {
  const { value } = await ElMessageBox.prompt(
    '注销后不可恢复：手机号将被释放、用户名匿名化、积分清零；交易凭证按法定年限匿名保留。\n请输入登录密码确认；验证码登录且未设置过密码的账号，可点击上方「登录密码」的获取验证码，将收到的验证码填入此处。',
    '注销账号',
    {
      confirmButtonText: '确认注销',
      cancelButtonText: '取消',
      inputType: 'password',
      inputPlaceholder: '请输入登录密码或短信验证码',
      type: 'warning'
    }
  ).catch(() => ({ value: null }))
  if (!value) return
  await deactivateAccount({ password: value })
  ElMessage.success('账号已注销，感谢你的使用')
  await userStore.logout().catch(() => {})
  router.push('/login')
}
</script>

<style scoped>
.cold-hint {
  font-size: var(--fs-sm);
  color: #909399;
}
.cold-hint.is-ok {
  color: #18a058;
}
.cold-hint.is-no {
  color: #e6a23c;
}

.profile-card {
  margin-bottom: 16px;
}

/* 页签容器：会员与优惠券 / 收货地址 / 账号与安全 */
.profile-tabs {
  margin-top: 16px;
}
.profile-tabs :deep(.el-tabs__header) {
  margin-bottom: 16px;
}
.profile-tabs :deep(.el-tabs__content) {
  overflow: visible;
}

/* 卡片间距 */
.profile-page :deep(.el-card) + :deep(.el-card) {
  margin-top: 16px;
}

.profile-head {
  display: flex;
  align-items: center;
  gap: 16px;
}
.profile-head :deep(.el-avatar) {
  background: linear-gradient(135deg, var(--green-mid), var(--el-color-primary-dark-2));
  font-size: var(--fs-2xl);
  font-weight: 600;
}

.profile-name {
  font-size: var(--fs-lg);
  font-weight: 600;
  color: var(--text-1);
  display: flex;
  align-items: center;
  gap: 8px;
}

.profile-sub {
  margin-top: 6px;
  font-size: var(--fs-sm);
  color: var(--text-4);
}

/* 资料卡右侧概览：地址 / 可领券 / 积分，填满半屏空白 */
.profile-quick {
  margin-left: auto;
  display: flex;
  gap: 40px;
  padding-right: 12px;
}
.pq-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.pq-item b {
  font-size: var(--fs-xl);
  font-weight: 700;
  color: var(--brand-green);
  line-height: 1.2;
}
.pq-item span {
  font-size: var(--fs-xs);
  color: var(--text-4);
}
@media (max-width: 760px) {
  .profile-quick {
    display: none;
  }
}

.section-title {
  margin: 0 0 16px;
  font-size: var(--fs-md);
  font-weight: 700;
  color: var(--text-1);
  display: flex;
  align-items: center;
  gap: 8px;
}
.section-title::before {
  content: "";
  width: 3px;
  height: 14px;
  border-radius: 2px;
  background: var(--brand-green);
}

.entry-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(110px, 1fr));
  gap: 12px;
}

.entry-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 18px 8px 16px;
  border-radius: var(--radius-md);
  background: linear-gradient(180deg, var(--bg-card), var(--green-tint-soft));
  border: 1px solid var(--border-2);
  cursor: pointer;
  transition: all 0.22s cubic-bezier(0.22, 0.61, 0.36, 1);
}

.entry-item:hover {
  background: var(--bg-card);
  border-color: var(--mint-border);
  transform: translateY(-2px);
  box-shadow: var(--shadow-hover);
}

.entry-icon {
  width: 42px;
  height: 42px;
  border-radius: var(--radius-md);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--bg-card);
  color: var(--brand-green);
  box-shadow: inset 0 0 0 1px var(--border-2);
  transition: all var(--transition-base);
}
.entry-item:hover .entry-icon {
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
  color: var(--text-invert);
  box-shadow: var(--shadow-brand);
}

.entry-label {
  font-size: var(--fs-sm);
  color: var(--text-2);
  font-weight: 500;
}

.account-actions {
  display: flex;
  gap: 12px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 16px;
}

.section-head .section-title {
  margin: 0;
}

.region-row {
  display: flex;
  gap: 8px;
}

.addr-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border-1);
  border-radius: 8px;
  margin-bottom: 10px;
  transition: border-color var(--transition-fast);
}

.addr-item.active {
  border-color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
}

.addr-receiver {
  font-weight: 600;
  color: var(--text-1);
  margin-right: 8px;
}

.addr-phone {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin-right: 8px;
}

.addr-detail {
  margin-top: 4px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.addr-actions {
  flex-shrink: 0;
}

.change-phone {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin: 0 0 12px;
}

.bind-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.bind-phone {
  font-size: var(--fs-sm);
  color: var(--text-2);
}

.bind-hint {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin: 10px 0 0;
}

.bind-row + .bind-hint {
  margin-top: 8px;
}

.dialog-code-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.addr-geo-row {
  display: flex;
  gap: 8px;
  width: 100%;
}

.addr-geo-hint {
  font-size: var(--fs-xs);
  line-height: 1.5;
  color: var(--text-4);
  margin: 6px 0 0;
}

.addr-geo-tag {
  font-size: var(--fs-xs);
  color: var(--text-4);
  margin-top: 4px;
}

.change-row {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}

.change-row .el-button {
  flex-shrink: 0;
}

.change-pwd-input {
  margin-bottom: 12px;
}

/* ===== 会员中心 ===== */
/* ===== 会员卡（品牌深绿渐变 + 金色等级徽章） ===== */
.member-card {
  position: relative;
  overflow: hidden;
  display: flex;
  align-items: center;
  gap: 28px;
  flex-wrap: wrap;
  padding: 22px 24px;
  margin-bottom: 16px;
  border-radius: var(--radius-lg);
  color: #fff;
  background:
    radial-gradient(120% 140% at 88% -20%, rgba(74, 222, 128, 0.28), transparent 60%),
    linear-gradient(120deg, #0b6b2c 0%, var(--brand-green-deep) 52%, var(--brand-green-dark) 100%);
  box-shadow: 0 14px 30px rgba(6, 78, 59, 0.26);
}

.mc-main {
  flex: 1 1 320px;
  min-width: 0;
  position: relative;
  z-index: 1;
}

.mc-tier {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.mc-tier-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 14px;
  border-radius: var(--radius-full);
  font-size: var(--fs-sm);
  font-weight: 700;
  letter-spacing: 0.5px;
  color: #4a2c00;
  background: linear-gradient(120deg, #fde68a, #f5c451);
  box-shadow: var(--shadow-sm);
}
.mc-tier-badge::before {
  content: "";
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #a16207;
}

.mc-rate {
  font-size: var(--fs-xs);
  color: #103a22;
  background: rgba(255, 255, 255, 0.86);
  border-radius: var(--radius-full);
  padding: 3px 10px;
  font-weight: 600;
}

.mc-title {
  margin: 14px 0 12px;
  font-size: var(--fs-xl);
  font-weight: 700;
  letter-spacing: 0.5px;
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.mc-brand {
  font-size: var(--fs-xs);
  letter-spacing: 3px;
  color: rgba(255, 255, 255, 0.5);
  font-weight: 500;
}

.mc-progress {
  max-width: 460px;
}
.mc-bar {
  height: 6px;
  border-radius: var(--radius-full);
  background: rgba(255, 255, 255, 0.18);
  overflow: hidden;
}
.mc-bar span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, var(--accent-lime), #fde68a);
  transition: width 0.6s var(--ease-spring);
}
.mc-tip {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  margin-top: 7px;
  font-size: var(--fs-xs);
  color: rgba(255, 255, 255, 0.66);
}

/* 会员日 + 复购价值条（6b/6c） */
.mc-memberday {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 9px;
}
.md-badge {
  font-size: var(--fs-xs);
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  color: rgba(255, 255, 255, 0.9);
}
.md-badge.today {
  background: #f59e0b;
  color: #1f2937;
}
.md-benefit {
  font-size: var(--fs-xs);
  color: rgba(255, 255, 255, 0.82);
}
.md-next {
  font-size: var(--fs-xs);
  color: rgba(255, 255, 255, 0.55);
}
.mc-repurchase {
  margin-top: 6px;
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: var(--fs-xs);
  color: rgba(255, 255, 255, 0.72);
}
.mc-repurchase b {
  color: #fff;
  font-weight: 600;
}

.mc-stats {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 6px;
  border-radius: var(--radius-md);
  background: rgba(255, 255, 255, 0.1);
  border: 1px solid var(--overlay-mid);
  backdrop-filter: blur(4px);
}
.mc-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  min-width: 74px;
  padding: 0 10px;
}
.mc-stat + .mc-stat {
  border-left: 1px solid var(--overlay-mid);
}
.mc-stat b {
  font-size: var(--fs-xl);
  font-weight: 700;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}
.mc-stat span {
  font-size: var(--fs-xs);
  color: rgba(255, 255, 255, 0.62);
}

/* 卡面装饰环 */
.mc-ring {
  position: absolute;
  border-radius: 50%;
  border: 1px solid rgba(255, 255, 255, 0.12);
  pointer-events: none;
}
.mc-ring-1 {
  width: 220px;
  height: 220px;
  right: -60px;
  top: -90px;
}
.mc-ring-2 {
  width: 320px;
  height: 320px;
  right: -110px;
  top: -140px;
  border-style: dashed;
  opacity: 0.6;
}

/* ===== 优惠券（票券造型） ===== */
.coupon-panel :deep(.el-card__body) {
  padding-top: 18px;
}
.head-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}
.coupon-count {
  font-size: var(--fs-xs);
  color: var(--text-4);
  background: var(--bg-page);
  border-radius: var(--radius-full);
  padding: 2px 10px;
}

.coupon-sub {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 4px 0 2px;
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-2);
}
.coupon-sub em {
  font-style: normal;
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--brand-green);
  background: var(--brand-green-tint);
  border-radius: var(--radius-full);
  padding: 0 7px;
  line-height: 18px;
}
.sub-dot {
  width: 6px;
  height: 6px;
  border-radius: 2px;
  background: linear-gradient(135deg, var(--green-mid), var(--brand-green-deep));
}

.coupon-empty {
  font-size: var(--fs-sm);
  color: var(--text-4);
  margin: 10px 0;
  padding: 14px;
  text-align: center;
  border: 1px dashed var(--border-1);
  border-radius: var(--radius-sm);
}

.coupon-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 12px;
  margin: 10px 0 18px;
}

.ticket {
  position: relative;
  display: flex;
  align-items: stretch;
  min-height: 84px;
  border: 1px solid var(--border-1);
  border-radius: var(--radius-sm);
  background: var(--bg-card);
  overflow: hidden;
  transition:
    transform var(--transition-fast),
    box-shadow var(--transition-fast),
    border-color var(--transition-fast);
}
.ticket:hover {
  transform: translateY(-2px);
  border-color: var(--mint-border);
  box-shadow: var(--shadow-md);
}
.ticket.exhausted {
  opacity: 0.55;
  filter: grayscale(0.4);
}
.ticket.claimed {
  opacity: 0.62;
  filter: grayscale(0.55);
}
.ticket.claimed .tk-action .el-button {
  cursor: not-allowed;
}
/* 会员专属券：卡片右上角金色角标 + 略带金调的边框 */
.ticket {
  position: relative;
}
.tk-lock {
  position: absolute;
  top: -8px;
  right: 8px;
  z-index: 1;
  padding: 1px 8px;
  border-radius: 8px;
  font-size: var(--fs-xs);
  color: #8a6100;
  background: linear-gradient(135deg, #ffe9b3, #ffd66e);
  box-shadow: var(--shadow-sm);
}
.tk-newbie {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: 7px;
  font-size: var(--fs-xs);
  line-height: 16px;
  vertical-align: 1px;
  color: var(--brand-accent-text);
  background: var(--accent-tint-warm);
}
.ticket.locked {
  border: 1px dashed #d9b75c;
}

.tk-amount {
  flex: none;
  width: 96px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  padding: 12px 6px;
  background: linear-gradient(160deg, var(--amber-tint-soft), var(--accent-tint-warm));
  border-right: 1px dashed var(--accent-border-warm);
}
.ticket.mine .tk-amount {
  background: linear-gradient(160deg, var(--brand-green-tint), var(--brand-green-mint));
  border-right-color: var(--mint-border);
}
.tk-amount b {
  font-size: 22px;
  line-height: 1.1;
  font-weight: 700;
  color: var(--brand-price);
  font-variant-numeric: tabular-nums;
}
.ticket.mine .tk-amount b {
  color: var(--brand-green-deep);
}
.tk-amount span {
  font-size: var(--fs-xs);
  color: var(--brand-accent-text);
}
.ticket.mine .tk-amount span {
  color: var(--brand-green-deep);
  opacity: 0.8;
}

/* 票券齿孔：卡券上下缘的半圆缺口 */
.ticket::before,
.ticket::after {
  content: "";
  position: absolute;
  left: 96px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: var(--bg-page);
  border: 1px solid var(--border-1);
  transform: translateX(-50%);
  z-index: 1;
}
.ticket::before {
  top: -7px;
}
.ticket::after {
  bottom: -7px;
}

.tk-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 6px;
  padding: 12px 14px;
}
.tk-name {
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-1);
  line-height: 1.4;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.tk-note {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: var(--fs-xs);
  color: var(--text-4);
}

.tk-action {
  display: flex;
  align-items: center;
  padding-right: 12px;
}

.tk-flag {
  font-size: var(--fs-xs);
  line-height: 16px;
  padding: 0 7px;
  border-radius: var(--radius-full);
  color: var(--brand-green-deep);
  background: var(--brand-green-mint);
  font-weight: 600;
  white-space: nowrap;
}

@media (max-width: 640px) {
  .member-card {
    padding: 18px;
    gap: 16px;
  }
  .mc-stats {
    width: 100%;
    justify-content: space-around;
  }
  .mc-stat {
    min-width: 0;
    flex: 1;
  }
  /* 窄屏下成长值提示改为纵向排列：升级引导句拿满卡片宽度，避免在窄列里生硬折行 */
  .mc-tip {
    flex-direction: column;
    gap: 2px;
  }
  .coupon-grid {
    grid-template-columns: 1fr;
  }
  /* 个人中心行内小按钮是移动端主操作：size=small 实测仅 24px 高，补足到 32px 热区 */
  .el-button--small {
    min-height: 32px;
    padding: 8px 12px;
  }
}

/* 会员卡操作：积分明细 / 支付方式 */
.mc-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 12px;
}
/* 容器已用 gap 控制间距，抵消 Element 相邻按钮自带的 margin-left，避免间距翻倍 */
.mc-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* 邀请有礼 */
.invite-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.invite-code-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--bg-subtle);
  border-radius: var(--radius-md);
  padding: 14px 16px;
}
.invite-code {
  font-size: 24px;
  font-weight: 700;
  letter-spacing: 4px;
  color: var(--brand-accent);
}
.invite-reward {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.invite-stats {
  display: flex;
  gap: 28px;
}
.invite-tips {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.8;
}

/* 卡密兑换 */
.cardkey-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.cardkey-input {
  display: flex;
  gap: 10px;
}
.cardkey-hint {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.cardkey-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 0;
  border-bottom: 1px dashed var(--border-2);
  font-size: var(--fs-sm);
}
.cardkey-code {
  font-family: Menlo, Consolas, monospace;
  letter-spacing: 1px;
  color: var(--brand-accent);
}
.cardkey-batch {
  color: var(--text-2);
  flex: 1;
  text-align: right;
}
.cardkey-time {
  color: var(--text-3);
  font-size: var(--fs-xs);
}

/* 绿色账本 */
.green-totals {
  display: flex;
  gap: 18px;
  margin-bottom: 8px;
}
.green-stat {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.green-stat b {
  font-size: var(--fs-lg);
  color: var(--brand-accent);
}
.green-stat span {
  font-size: var(--fs-xs);
  color: var(--text-2);
}
.green-caliber {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
  margin-bottom: 10px;
}
.green-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 0;
  border-bottom: 1px dashed var(--border-1);
  font-size: var(--fs-xs);
}
.green-row:last-of-type {
  border-bottom: none;
}
.green-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.green-order {
  font-weight: 500;
  color: var(--text-1);
  font-size: var(--fs-sm);
}
.green-meta {
  color: var(--text-2);
}
.green-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
}
.green-link {
  margin-top: 6px;
}

/* 电子会员卡 */
.mcard {
  background: linear-gradient(135deg, #0e7a4d, #12915b 55%, #1aa76a);
  color: #fff;
  border-radius: 14px;
  padding: 18px;
}
.mcard-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.mcard-brand {
  font-size: var(--fs-base);
  letter-spacing: 1px;
  opacity: 0.95;
}
.mcard-no {
  font-size: 22px;
  font-weight: 700;
  letter-spacing: 3px;
  margin: 16px 0 10px;
}
.mcard-barcode {
  background: #fff;
  border-radius: 6px;
  padding: 8px 10px;
  display: flex;
  align-items: stretch;
  gap: 1px;
  height: 56px;
}
.mcard-bar {
  display: inline-block;
  background: #111;
  height: 100%;
}
.mcard-barcode-num {
  text-align: center;
  font-size: var(--fs-sm);
  letter-spacing: 4px;
  margin-top: 6px;
  opacity: 0.95;
}
.mcard-meta {
  font-size: var(--fs-xs);
  opacity: 0.85;
  margin-top: 8px;
}
.mcard-benefits {
  font-size: var(--fs-xs);
  opacity: 0.9;
  margin-top: 4px;
}

/* 积分明细 */
.points-head {
  font-size: var(--fs-sm);
  color: var(--text-2);
  margin-bottom: 10px;
}
.points-list {
  max-height: 340px;
  overflow-y: auto;
}
.points-empty {
  text-align: center;
  color: var(--text-3);
  font-size: var(--fs-sm);
  padding: 24px 0;
}
.points-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px dashed var(--border-1);
}
.points-row:last-child {
  border-bottom: none;
}
.points-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.points-type {
  font-size: var(--fs-sm);
  font-weight: 500;
}
.points-remark {
  font-size: var(--fs-xs);
  color: var(--text-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.points-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
  flex-shrink: 0;
}
.points-delta {
  font-size: var(--fs-base);
  font-weight: 600;
}
.points-delta.plus {
  color: var(--brand-accent);
}
.points-delta.minus {
  color: var(--brand-price);
}
.points-balance,
.points-time {
  font-size: var(--fs-xs);
  color: var(--text-3);
}
.points-pager {
  margin-top: 10px;
  justify-content: flex-end;
}

/* 支付方式 */
.pay-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px;
  border: 1px solid var(--border-1);
  border-radius: var(--radius-md);
  margin-bottom: 10px;
  cursor: pointer;
  transition: border-color var(--transition-fast);
}
.pay-row.active {
  border-color: var(--brand-accent);
  background: var(--bg-subtle);
}
.pay-row.disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.pay-name {
  font-size: var(--fs-base);
  font-weight: 500;
  display: flex;
  align-items: center;
  gap: 8px;
}
.pay-desc {
  font-size: var(--fs-xs);
  color: var(--text-2);
  margin-top: 2px;
}
.pay-check {
  color: var(--brand-accent);
  font-weight: 700;
  font-size: var(--fs-md);
  width: 18px;
  text-align: center;
}
.pay-autopay {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 12px 2px;
  font-size: var(--fs-sm);
}
.pay-note {
  font-size: var(--fs-xs);
  color: var(--text-3);
  line-height: 1.6;
}
</style>
