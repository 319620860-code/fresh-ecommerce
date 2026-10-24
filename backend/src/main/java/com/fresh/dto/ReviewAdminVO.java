package com.fresh.dto;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 商家端评价管理 VO：本店商品的评价 + 商家回复。
 */
@Data
public class ReviewAdminVO {

    private Long id;
    private Long productId;
    private String productName;
    private String productImage;
    /** 关联订单号 */
    private String orderNo;
    /** 评价人昵称（匿名时脱敏） */
    private String userNickname;
    /** 评分 1-5 */
    private Integer rating;
    private String content;
    /** 评价图片列表 */
    private List<String> images;
    /** 商家回复（未回复为 null） */
    private String reply;
    private LocalDateTime createdAt;
}
