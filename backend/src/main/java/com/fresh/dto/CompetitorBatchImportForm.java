package com.fresh.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 竞品批次导入入参（P0-4）。
 *
 * <p>服务端以 stores/skus 的实际条数复核 actualCount；successCount 默认按
 * {@code 探测数 - 失败数 - 空成功数} 计算，空成功永远不会被算进成功。</p>
 */
@Data
public class CompetitorBatchImportForm {

    /** 批次幂等键 */
    @NotBlank(message = "batchKey 不能为空")
    private String batchKey;

    /** QIFRESH/DINGDONG/PUPU/HEMA/SAMS */
    @NotBlank(message = "competitor 不能为空")
    private String competitor;

    /** 实测时间；为空取当前时间 */
    private LocalDateTime capturedAt;

    /** API/APP/HTML/PROTOCOL */
    @NotBlank(message = "source 不能为空")
    private String source;

    /** L1/L1+/L2/L3/L4 */
    @NotBlank(message = "evidenceLevel 不能为空")
    private String evidenceLevel;

    /** 探测接口/用例数 */
    private Integer endpointCount;

    /** 竞品自报总数；无自报口径不传 */
    private Integer reportedTotal;

    /** 实采条数；为空按 stores/skus 条数自动推断 */
    private Integer actualCount;

    /** 失败条数 */
    private Integer failedCount;

    /** 空成功条数（errcode=0 但 data 为空） */
    private Integer emptySuccessCount;

    private String note;

    @Valid
    private List<StoreItem> stores = new ArrayList<>();

    @Valid
    private List<SkuItem> skus = new ArrayList<>();

    @Valid
    private List<CityCountItem> cityCounts = new ArrayList<>();

    /** 门店快照行 */
    @Data
    public static class StoreItem {

        @NotBlank(message = "城市不能为空")
        private String city;

        /** SUPERMARKET/LIFE */
        private String storeFormat;

        @NotBlank(message = "门店名不能为空")
        private String storeName;

        private String address;

        private BigDecimal latitude;

        private BigDecimal longitude;

        private LocalTime onlineStart;

        private LocalTime onlineEnd;
    }

    /** SKU 快照行 */
    @Data
    public static class SkuItem {

        private String storeName;

        private String categoryName;

        @NotBlank(message = "SKU 名称不能为空")
        private String skuName;

        private String specText;

        private BigDecimal price;

        private BigDecimal originalPrice;
    }

    /** 城市×业态自报数行 */
    @Data
    public static class CityCountItem {

        @NotBlank(message = "城市不能为空")
        private String city;

        /** SUPERMARKET/LIFE/ALL */
        private String storeFormat;

        private Integer reportedTotal;
    }
}
