"""回归套件删测试小号时，订单子行要按引用图一起删干净。

本仓库对 `order` 没有外键（43 张表零 FK），套件只删 payment / order_item / `order`
就会把 logistics_trace、order_item_batch、order_refund、review 等子行留在库里，
`tests/seed_coverage_audit.py` 的「引用完整性」体检（各项须为 0）随即报无主行——
红的是上一轮测试的残渣，不是被测功能（2026-10-28 隔离库整链实测：17 条无主
logistics_trace、5 条无主 order_item_batch、4 条无主 order_refund）。

子表清单从 information_schema 现取，与体检同一口径：手写漏一张就静默留孤儿。
"""


def _tables(db, column, exclude=()):
    got = db("SELECT TABLE_NAME FROM information_schema.COLUMNS "
             "WHERE COLUMN_NAME='%s' AND TABLE_SCHEMA=DATABASE()" % column)
    return [t for t in got.split() if t and t.lower() not in exclude]


def purge_user_orders(db, uid):
    """删净该账号名下的订单与全部子行，返回被清理的子表名列表（供套件打印断言）。

    先删挂在 `order_item_id` 上的孙表行，再删挂在 `order_id` 上的子表行（含 order_item
    自身），最后删 `order`——反过来会让孙表行失去父明细，等于换一批孤儿。
    """
    uid = int(uid)
    orders = "(SELECT id FROM `order` WHERE user_id=%d)" % uid
    items = "(SELECT id FROM order_item WHERE order_id IN %s)" % orders
    touched = []
    for t in _tables(db, "order_item_id", exclude=("order_item",)):
        db("DELETE FROM `%s` WHERE order_item_id IN %s" % (t, items))
        touched.append(t)
    for t in _tables(db, "order_id", exclude=("order",)):
        db("DELETE FROM `%s` WHERE order_id IN %s" % (t, orders))
        touched.append(t)
    db("DELETE FROM `order` WHERE user_id=%d" % uid)
    return touched
