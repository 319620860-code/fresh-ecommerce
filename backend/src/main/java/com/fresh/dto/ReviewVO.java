package com.fresh.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 商品评价 VO。
 */
@Data
public class ReviewVO {

    private Long id;

    /** 评分 1-5 */
    private Integer rating;

    private String content;

    /** 评价图片列表 */
    private List<String> images;

    /** 是否匿名 */
    private Integer anonymous;

    /** 展示用昵称（匿名时显示「匿名用户」） */
    private String userNickname;

    /** 商家回复 */
    private String reply;

    private LocalDateTime createdAt;
}
