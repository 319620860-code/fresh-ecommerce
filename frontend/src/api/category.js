import request from './request'

/* 分类树会话级缓存：顶栏导航与首页金刚区共用同一数据源，onMounted 并行触发同页双请求；
   分类树极少变动，60s TTL 覆盖商家端改分类后的用户端刷新延迟；
   inflight 去重解决「两个组件同一 tick 并行调用」的竞态（缓存只在响应回来后写，挡不住并行） */
let treeCache = null
let treeCacheAt = 0
let inflight = null
const TREE_TTL = 60 * 1000

/** 分类树（含二级分类） */
export function categoryTree() {
  const now = Date.now()
  if (treeCache && now - treeCacheAt < TREE_TTL) {
    return Promise.resolve({ code: 200, data: treeCache })
  }
  if (inflight) return inflight
  inflight = request
    .get('/categories')
    .then((res) => {
      if (res && res.code === 200 && res.data) {
        treeCache = res.data
        treeCacheAt = Date.now()
      }
      return res
    })
    .finally(() => {
      inflight = null
    })
  return inflight
}

/** 供测试或主动失效使用 */
export function invalidateCategoryTreeCache() {
  treeCache = null
  treeCacheAt = 0
}
