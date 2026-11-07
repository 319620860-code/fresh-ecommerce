-- ============================================================
-- P0-4 竞品只读快照库（批次 / 门店 / SKU / 城市×业态对账）
-- 口径来源：docs/竞争力提升方案.md 第 1.4 节 C1 与第 4.4 节 D1
-- 说明：
--   1) 四张表只读，不参与交易、不影响订单/商品主链路；
--   2) 差额 = reported_total - actual_count，非 0 即批次 DEGRADED；
--   3) 空成功（errcode=0 但 data 为空）单列 empty_success_count，不计入 success_count；
--   4) 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
-- 执行：mysql -uroot -p --default-character-set=utf8mb4 fresh_ecommerce < sql/migration_p0_competitor_snapshot.sql
-- ============================================================

USE fresh_ecommerce;

CREATE TABLE IF NOT EXISTS comp_crawl_batch (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    batch_key           VARCHAR(64)  NOT NULL COMMENT '批次幂等键：同键重复导入直接拒绝',
    competitor          VARCHAR(20)  NOT NULL COMMENT 'QIFRESH/DINGDONG/PUPU/HEMA/SAMS',
    captured_at         DATETIME     NOT NULL COMMENT '实测时间',
    source              VARCHAR(32)  NOT NULL COMMENT '数据来源：API/APP/HTML/PROTOCOL',
    evidence_level      VARCHAR(8)   NOT NULL COMMENT 'L1/L1+/L2/L3/L4',
    endpoint_count      INT          NOT NULL DEFAULT 0 COMMENT '本批次探测的接口/用例数',
    reported_total      INT          DEFAULT NULL COMMENT '竞品自报总数；无自报口径时为 NULL',
    actual_count        INT          NOT NULL DEFAULT 0 COMMENT '实采条数（门店数或 SKU 数或用例数）',
    success_count       INT          NOT NULL DEFAULT 0 COMMENT '成功条数（已剔除空成功）',
    empty_success_count INT          NOT NULL DEFAULT 0 COMMENT '空成功：errcode=0 但 data 为空，不计入成功',
    status              VARCHAR(12)  NOT NULL DEFAULT 'OK' COMMENT 'OK-可作对照基线 DEGRADED-差额/空成功异常',
    status_reason       VARCHAR(255) DEFAULT NULL COMMENT '状态原因（差额、空成功条数或城市对账不一致）',
    note                VARCHAR(255) DEFAULT NULL COMMENT '批次备注（样本边界、协议说明等）',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_batch_key (batch_key),
    KEY idx_competitor_time (competitor, captured_at)
) ENGINE = InnoDB COMMENT = '竞品采集批次（只读快照，不参与交易）';

CREATE TABLE IF NOT EXISTS comp_store_snapshot (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    batch_id     BIGINT       NOT NULL COMMENT 'comp_crawl_batch.id',
    competitor   VARCHAR(20)  NOT NULL,
    city         VARCHAR(50)  NOT NULL COMMENT '城市',
    store_format VARCHAR(20)  DEFAULT NULL COMMENT 'SUPERMARKET-超市 LIFE-生活',
    store_name   VARCHAR(100) NOT NULL COMMENT '门店名',
    address      VARCHAR(255) DEFAULT NULL,
    latitude     DECIMAL(9, 6) DEFAULT NULL,
    longitude    DECIMAL(9, 6) DEFAULT NULL,
    online_start TIME         DEFAULT NULL COMMENT '线上营业开始',
    online_end   TIME         DEFAULT NULL COMMENT '线上营业结束',
    PRIMARY KEY (id),
    UNIQUE KEY uk_batch_store (batch_id, competitor, store_name),
    KEY idx_batch_city (batch_id, city),
    KEY idx_competitor_city (competitor, city)
) ENGINE = InnoDB COMMENT = '竞品门店快照（按批次只读）';

CREATE TABLE IF NOT EXISTS comp_sku_snapshot (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    batch_id       BIGINT        NOT NULL COMMENT 'comp_crawl_batch.id',
    competitor     VARCHAR(20)   NOT NULL,
    store_name     VARCHAR(100)  DEFAULT NULL COMMENT '抓取来源门店',
    category_name  VARCHAR(50)   DEFAULT NULL,
    sku_name       VARCHAR(120)  NOT NULL,
    spec_text      VARCHAR(60)   DEFAULT NULL,
    price          DECIMAL(10, 2) DEFAULT NULL,
    original_price DECIMAL(10, 2) DEFAULT NULL,
    captured_at    DATETIME      NOT NULL,
    PRIMARY KEY (id),
    KEY idx_batch (batch_id),
    KEY idx_name (sku_name),
    KEY idx_competitor_store (competitor, store_name)
) ENGINE = InnoDB COMMENT = '竞品 SKU 样本快照（只读，样本不等于全量）';

CREATE TABLE IF NOT EXISTS comp_city_reconcile (
    id             BIGINT      NOT NULL AUTO_INCREMENT,
    batch_id       BIGINT      NOT NULL COMMENT 'comp_crawl_batch.id',
    competitor     VARCHAR(20) NOT NULL,
    city           VARCHAR(50) NOT NULL,
    store_format   VARCHAR(20) NOT NULL DEFAULT 'ALL' COMMENT 'SUPERMARKET/LIFE/ALL（ALL 为城市合计行）',
    reported_total INT         DEFAULT NULL COMMENT '该城市×业态竞品自报数；无自报口径时为 NULL',
    actual_count   INT         NOT NULL DEFAULT 0 COMMENT '该城市×业态实采数',
    PRIMARY KEY (id),
    UNIQUE KEY uk_batch_city_format (batch_id, city, store_format)
) ENGINE = InnoDB COMMENT = '竞品城市×业态上报数 vs 实采数对账';
