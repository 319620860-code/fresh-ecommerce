import request from './request'

/* 缓存一致性：列表/热销/推荐不再做跨请求 TTL 缓存，只保留 in-flight 去重。
   生鲜改价、上下架、活动开始/结束都可能发生在他端，浏览器无法收到推送；
   任何 TTL 都会让「改了价前台还是老价」。保留 INFLIGHT 仅合并同一 tick 的并发请求。 */
const CACHE = new Map()
const INFLIGHT = new Map()
const TTL = { list: 0, hot: 0, recommend: 0 }

function cached(key, ttl, fn) {
  const now = Date.now()
  const hit = CACHE.get(key)
  if (hit && now - hit.at < ttl) return Promise.resolve(hit.res)
  if (INFLIGHT.has(key)) return INFLIGHT.get(key)
  const p = fn()
    .then((res) => {
      if (res && res.code === 200 && ttl > 0) CACHE.set(key, { at: Date.now(), res })
      return res
    })
    .finally(() => INFLIGHT.delete(key))
  INFLIGHT.set(key, p)
  return p
}

/** 主动失效（商家改商品后、或测试用） */
export function invalidateProductCache() {
  CACHE.clear()
}

/**
 * 商品分页查询（30s 缓存，key 含全部筛选条件与分页）
 * @param {Object} params { categoryId, keyword, merchantId, freshnessLevel, coldChain, discount, sort, page, size }
 */
export function productList(params = {}) {
  const key = 'list:' + JSON.stringify(params)
  return cached(key, TTL.list, () => request.get('/products', { params }))
}

/**
 * 商品详情（不缓存：库存/价格实时性优先）
 * @param {Number|String} id 商品 ID
 * @param {Number} [specId] 指定规格：失效/不属于该商品时后端返回 code=409，不回落基础价
 */
export function productDetail(id, specId, config = {}) {
  return request.get(`/products/${id}`, {
    ...config,
    params: specId ? { specId } : undefined
  })
}

/** 扫码购：按条码取商品概要（公开） */
export function productScan(code) {
  return request.get('/products/scan', { params: { code } })
}

/** 商品参数对比（2-4 件，公开）：{products, rows[{key,label,values,diff}]} */
export function productCompare(ids) {
  return request.get('/products/compare', { params: { ids: ids.join(',') } })
}

/** 热销榜（60s 缓存） */
export function productHot(limit = 8) {
  return cached('hot:' + limit, TTL.hot, () => request.get('/products/hot', { params: { limit } }))
}

/**
 * 智能推荐（60s 缓存，登录态变化时由调用方失效）
 * @param {Object} params { productId 种子商品（详情页相似推荐）, categoryId 偏好分类, limit }
 */
export function productRecommend(params = {}) {
  return cached('rec:' + JSON.stringify(params), TTL.recommend, () =>
    request.get('/products/recommend', { params })
  )
}

/**
 * 搜索同义词建议：输入无结果时返回同组别名（如「番茄」→「西红柿」），用于「你是不是想找」提示
 * @param {String} keyword
 */
export function productSearchSuggest(keyword) {
  return request.get('/products/search-suggest', { params: { keyword } })
}

/**
 * 冷链温控曲线（D3 品质可视化）：最近 limit 条温控采样（时间正序）
 * 仅冷链商品有数据，非冷链返回空列表
 */
export function productColdChain(id, limit = 24) {
  return request.get(`/products/${id}/cold-chain`, { params: { limit } })
}

/** 登记到货提醒（商品恢复供应后站内信通知，同一商品重复登记幂等） */
export function productArrivalReminder(id) {
  return request.post(`/products/${id}/arrival-reminder`)
}
