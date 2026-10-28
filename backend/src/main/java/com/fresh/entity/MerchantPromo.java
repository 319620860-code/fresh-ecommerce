package com.fresh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 店铺宣传页配置：进店链接、页尾二维码、分槽宣传图。
 */
@Data
@TableName("merchant_promo")
public class MerchantPromo {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long merchantId;

    /** 进店链接（http/https/weixin） */
    private String link;

    /** 页尾二维码文件名（存于 upload.dir/promo） */
    private String qrFile;

    /** 分槽宣传图：slot -> {file, updatedAt} 的 JSON */
    private String imgsJson;

    private LocalDateTime updatedAt;
}
