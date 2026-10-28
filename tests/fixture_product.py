"""回归套件的商品夹具：现售目录里选不出合格商品时，自建一件一次性商品顶上。

演示商品会被整轮链式回归单向消耗（库存只减不还、别的套件会下架或改价），种子本身
还会把商品置成「预售中」「冷链」等业务态。这两类条件都是随轮次变化的量，把它们当成
选品筛选项，红就会落在夹具阶段并把后面的断言整段吞掉（见 docs/07-问题与修复台账.md
㉗/㉘，实测同店 ≥39.5 元三件商品分别是「库存 1」「预售中」「冷链」，池子为空）。

用法（套件的 db() 直接传进来，各套件的 MySQL 目标不同）：
    import fixture_product as fx
    pid = fx.pick(db, merchant_id=mid, min_price=39.5) or fx.provision(db, mid)
    ...
    fx.retire(db, pid)      # 收尾下架自备夹具
"""

import time

FIXTURE_SUBTITLE = "回归测试夹具，非演示商品"


def _text(value):
    """各套件的 db() 返回值口径不同（多数已 strip 成 str，个别直接给 int），统一成 str。"""
    return "" if value is None else str(value).strip()


def _id(value):
    s = _text(value)
    return int(s) if s.isdigit() else None


def is_fixture(name):
    """按商品名前缀识别夹具行，供套件做「位置式取第一行」时排除残留夹具。"""
    text = _text(name)
    return any(text.startswith(tag) for tag in FIXTURE_NAME_TAGS)


def _db(db, sql):
    return _text(db(sql))


FIXTURE_NAME_TAGS = ("回归夹具商品", "运力回归商品", "生命周期回归商品", "缺口回归商品",
                     "能力回归商品", "布尔容错回归商品", "并发回归商品")


def pick(db, merchant_id=None, min_price=0, min_stock=1, allow_cold=False,
         exclude_presale=True, exclude_dropship=True):
    """按条件从现售目录选一件演示商品（按销量优先），选不出返回 None。

    排除夹具行：夹具会被别的套件按业务键回收（下架或删行），拿它当选中商品会让
    两个套件抢同一行，前台详情还会因下架返回 code=500/data=null。
    """
    sql = ("SELECT id FROM product WHERE status=1 AND stock>=%d AND price>=%g"
           % (min_stock, min_price))
    for tag in FIXTURE_NAME_TAGS:
        sql += " AND name NOT LIKE '%s %%'" % tag
    if merchant_id:
        sql += " AND merchant_id=%s" % _text(merchant_id)
    if not allow_cold:
        sql += " AND cold_chain_required=0"
    if exclude_dropship:
        sql += " AND IFNULL(fulfillment_mode,'')<>'DROPSHIP'"
    if exclude_presale:
        sql += " AND id NOT IN (SELECT product_id FROM presale_activity WHERE end_time > NOW())"
    return _id(db(sql + " ORDER BY sales DESC, id LIMIT 1"))


def provision(db, merchant_id=None, price=45.00, stock=200, name="回归夹具商品"):
    """自建一件常温、非直发、在售的商品，返回新行 id；条件不足时返回 None。

    category_id 要先单独查：MySQL 不允许在 INSERT ... VALUES 的子查询里再引用同一张
    product 表（ER_UPDATE_TABLE_USED）。
    """
    mid = _id(merchant_id if merchant_id else
              db("SELECT id FROM merchant WHERE audit_status='APPROVED' ORDER BY id LIMIT 1"))
    cat = _id(db("SELECT category_id FROM product ORDER BY id LIMIT 1"))
    if not mid or not cat:
        return None
    tag = "%s %d" % (name, int(time.time()) % 1000000)
    db("INSERT INTO product (merchant_id, category_id, name, subtitle, price, stock, unit, "
       "cold_chain_required, fulfillment_mode, status) "
       "VALUES (%d, %d, '%s', '%s', %.2f, %d, '份', 0, 'HOLD', 1)"
       % (mid, cat, tag, FIXTURE_SUBTITLE, price, stock))
    return _id(db("SELECT id FROM product WHERE name='%s'" % tag))


def retire(db, product_id):
    """下架自备夹具，让前台/搜索/商家看板都不再显示。

    只下架不删行：order_item.product_id 不允许为空，删行会给本轮的测试订单留下悬空引用，
    把「引用完整性 18 项全 0」的体检变成新的红。
    """
    if product_id:
        db("UPDATE product SET status=0 WHERE id=%d" % int(product_id))
    return _id(_db(db, "SELECT COUNT(*) FROM product WHERE id=%d AND status=1" % int(product_id or 0)))


def dispose(db, product_id):
    """收尾自备夹具，返回 (处理方式, 是否干净)。

    本套件将订单一并删除时（如 p1_lifecycle 会删掉测试小号的 order_item）直接删行，
    不给主库留残渣；订单还在时就只能下架——order_item.product_id 非空，删行会给
    这些订单造出悬空引用，把「引用完整性 18 项全 0」的体检变成新的红。
    """
    if not product_id:
        return ("none", True)
    pid = int(product_id)
    refs = _db(db, "SELECT COUNT(*) FROM order_item WHERE product_id=%d" % pid)
    if refs in ("0", ""):
        db("DELETE FROM product WHERE id=%d" % pid)
        return ("删行", _db(db, "SELECT COUNT(*) FROM product WHERE id=%d" % pid) == "0")
    return ("下架", not retire(db, pid))


def residue(db):
    """库里残留的夹具行数（已下架也算），供套件收尾与体检核对。"""
    where = " WHERE " + " OR ".join("name LIKE '%s %%'" % t for t in FIXTURE_NAME_TAGS)
    return _id(_db(db, "SELECT COUNT(*) FROM product" + where)) or 0


def candidates(db, merchant_id=None, min_price=0):
    """失败诊断：把同价位候选的库存与业务态逐个列出来，红的时候一眼能看出卡在哪一态。"""
    where = "WHERE price>=%g" % min_price
    if merchant_id:
        where += " AND merchant_id=%s" % _text(merchant_id)
    return _db(db, "SELECT GROUP_CONCAT(CONCAT(id,':stock',stock,'/cold',cold_chain_required,"
                   "'/',IFNULL(fulfillment_mode,'-'),'/sale',status,"
                   "'/presale',EXISTS(SELECT 1 FROM presale_activity pa "
                   "WHERE pa.product_id=product.id AND pa.end_time>NOW()))) "
                   "FROM product %s" % where)
