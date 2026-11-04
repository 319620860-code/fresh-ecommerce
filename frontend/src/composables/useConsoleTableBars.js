/**
 * 控制台宽表统一增强（商家中心 / 平台管理后台共用）
 *
 * 背景：Element Plus 的 el-table 只在「表格底部」给横向滚动条，列总宽超出视口时，
 * 用户得先滚到长表格的表尾才能左右拖动；同时 10 行以上的表格会把分页器顶出视口，
 * 看起来像「分页没生效」。逐页改 20 多个列表页既重复又容易漏，因此统一在布局层做增强：
 *
 *  1) 给每张表格包一层自有外壳（shell），在表格上方插入一条「常驻可见」的拖动条；
 *     拖动条与 el-table 内部的 .el-scrollbar__wrap 双向同步（拖顶部 / 拖底部 / 滚轮都同步）。
 *  2) 若同一张卡片里表格后面紧跟分页器，则按视口剩余高度给出像素级 max-height，
 *     让表格内部纵向滚动，分页器留在屏幕内。
 *  3) 外壳是我们自己创建的 DOM 节点：Vue 重渲染只会重刷 el-table 自身的 class/style，
 *     不会冲掉外壳上的 CSS 变量，避免把样式注入 Vue 托管节点导致的失效。
 *
 * 配套样式见 styles/index.css 的 .console-table-shell / .console-table-topbar。
 */
import { onMounted, onBeforeUnmount, watch } from 'vue'
import { useRoute } from 'vue-router'

const MIN_TABLE_H = 220
const MIN_BODY_H = 140
const FOLLOWING = 4 // Node.DOCUMENT_POSITION_FOLLOWING：分页器排在表格之后

function findWrap(root) {
  return (
    root.querySelector('.el-table__body-wrapper .el-scrollbar__wrap') ||
    root.querySelector('.el-table__body-wrapper')
  )
}

function setLeft(state, value) {
  const wrap = state.wrap
  const max = wrap.scrollWidth - wrap.clientWidth
  wrap.scrollLeft = Math.max(0, Math.min(max, value))
}

function measureBar(state) {
  const { bar, thumb, wrap } = state
  if (!bar || !thumb) return
  const track = bar.clientWidth
  const thumbWidth = Math.max(40, Math.round((track * wrap.clientWidth) / (wrap.scrollWidth || 1)))
  const max = Math.max(1, wrap.scrollWidth - wrap.clientWidth)
  thumb.style.width = `${thumbWidth}px`
  thumb.style.transform = `translateX(${Math.round(((track - thumbWidth) * wrap.scrollLeft) / max)}px)`
}

function createBar(state) {
  const bar = document.createElement('div')
  bar.className = 'console-table-topbar'
  bar.tabIndex = 0
  bar.setAttribute('role', 'scrollbar')
  bar.setAttribute('aria-label', '表格横向滚动条，可拖动或使用左右方向键')
  bar.innerHTML = '<div class="console-table-topbar-thumb"></div>'
  const thumb = bar.firstElementChild
  state.shell.insertBefore(bar, state.root)
  state.bar = bar
  state.thumb = thumb

  bar.addEventListener('mousedown', (e) => {
    if (e.button !== 0) return
    e.preventDefault()
    const rect = bar.getBoundingClientRect()
    const thumbWidth = thumb.getBoundingClientRect().width
    const usable = Math.max(1, rect.width - thumbWidth)
    const max = state.wrap.scrollWidth - state.wrap.clientWidth
    // 点在轨道空白处先跳到对应位置，再按位移拖动；点在滑块上则直接拖动
    if (e.target !== thumb) setLeft(state, ((e.clientX - rect.left - thumbWidth / 2) / usable) * max)
    const startX = e.clientX
    const startLeft = state.wrap.scrollLeft
    const onMove = (ev) => setLeft(state, startLeft + ((ev.clientX - startX) * max) / usable)
    const onUp = () => {
      window.removeEventListener('mousemove', onMove)
      window.removeEventListener('mouseup', onUp)
      state.dragCleanup = null
    }
    state.dragCleanup = onUp
    window.addEventListener('mousemove', onMove)
    window.addEventListener('mouseup', onUp)
  })

  bar.addEventListener('keydown', (e) => {
    const step = 48
    if (e.key === 'ArrowRight') setLeft(state, state.wrap.scrollLeft + step)
    else if (e.key === 'ArrowLeft') setLeft(state, state.wrap.scrollLeft - step)
    else if (e.key === 'Home') setLeft(state, 0)
    else if (e.key === 'End') setLeft(state, state.wrap.scrollWidth)
    else if (e.key === 'PageDown') setLeft(state, state.wrap.scrollLeft + state.wrap.clientWidth)
    else if (e.key === 'PageUp') setLeft(state, state.wrap.scrollLeft - state.wrap.clientWidth)
    else return
    e.preventDefault()
  })
  measureBar(state)
}

function fitHeight(state) {
  if (!state.pager) return
  const top = state.shell.getBoundingClientRect().top
  const headerH = state.root.querySelector('.el-table__header-wrapper')?.offsetHeight || 40
  const pagerH = state.pager.offsetHeight || 32
  // 预留顶部拖动条 + 分页器上边距 + 主内容区底部内边距
  const maxH = Math.max(MIN_TABLE_H, Math.round(window.innerHeight - top - pagerH - 28))
  state.shell.style.setProperty('--shell-max-h', `${maxH}px`)
  state.shell.style.setProperty('--shell-body-max-h', `${Math.max(MIN_BODY_H, maxH - headerH)}px`)
}

function refreshOne(state) {
  const overflow = state.wrap.scrollWidth - state.wrap.clientWidth
  if (overflow > 1 && !state.bar) createBar(state)
  else if (overflow <= 1 && state.bar) {
    state.bar.remove()
    state.bar = null
    state.thumb = null
  }
  fitHeight(state)
  measureBar(state)
}

export function useConsoleTableBars() {
  const route = useRoute()
  let states = []
  let disposed = false
  const scanTimers = []
  const delays = []

  function unwrapAll() {
    states.forEach((state) => {
      state.wrap.removeEventListener('scroll', state.onScroll)
      state.resizeObserver?.disconnect()
      state.dragCleanup?.()
      const parent = state.shell.parentNode
      if (parent) {
        // 外壳里可能混进了 Vue 后插入的兄弟节点（如通知高亮提示条），逐个原序挪回去，
        // 否则直接删外壳会把 Vue 仍认为已挂载的节点一起丢掉
        while (state.shell.firstChild) {
          const child = state.shell.firstChild
          if (child === state.bar) child.remove()
          else parent.insertBefore(child, state.shell)
        }
      }
      state.bar = null
      state.shell.remove()
    })
    states = []
  }

  function scan() {
    if (disposed) return
    unwrapAll()
    const main = document.querySelector('.console-main')
    if (!main) return
    main.querySelectorAll('.el-table').forEach((root) => {
      const wrap = findWrap(root)
      if (!wrap) return
      const shell = document.createElement('div')
      shell.className = 'console-table-shell'
      root.parentNode.insertBefore(shell, root)
      shell.appendChild(root)

      const state = { root, wrap, shell, bar: null, thumb: null, pager: null, dragCleanup: null }
      const card = root.closest('.el-card') || shell.parentElement
      const pager = card?.querySelector('.el-pagination')
      const tablesInCard = card ? [...card.querySelectorAll('.el-table')] : [root]
      // 只给「紧挨着分页器的最后一张表格」限高，避免把同页其他小表格也压矮
      if (
        pager &&
        tablesInCard[tablesInCard.length - 1] === root &&
        root.compareDocumentPosition(pager) & FOLLOWING
      ) {
        state.pager = pager
        shell.classList.add('console-table-shell--fit')
      }

      state.onScroll = () => measureBar(state)
      wrap.addEventListener('scroll', state.onScroll, { passive: true })
      if (typeof ResizeObserver !== 'undefined') {
        state.resizeObserver = new ResizeObserver(() => refreshOne(state))
        state.resizeObserver.observe(wrap)
      }
      states.push(state)
      refreshOne(state)
    })
  }

  function scheduleScan() {
    scanTimers.forEach(clearTimeout)
    scanTimers.length = 0
    // 路由切换后组件挂载、以及列表数据异步返回各扫一次，避免漏掉后渲染的表格
    ;[260, 900].forEach((ms) => scanTimers.push(setTimeout(scan, ms)))
  }

  function onWindowResize() {
    states.forEach(refreshOne)
  }

  watch(() => route.fullPath, scheduleScan)

  onMounted(() => {
    window.addEventListener('resize', onWindowResize)
    scheduleScan()
    // 首屏若接口较慢，再补一次兜底扫描
    delays.push(setTimeout(scheduleScan, 1800))
  })

  onBeforeUnmount(() => {
    disposed = true
    scanTimers.forEach(clearTimeout)
    delays.forEach(clearTimeout)
    window.removeEventListener('resize', onWindowResize)
    unwrapAll()
  })
}
