package com.fresh.dto;

import lombok.Data;

import java.util.List;

/**
 * 消费者端「节气秒杀专场」VO：当前节气上下文 + 该节气的秒杀场次。
 *
 * <p>页头文案（节气名 / 季节 / 主题 / 提示 / 下一个节气）由服务端按公历当天算出，
 * 与演示镜像 {@code lib/solar-term.js} 同表同判据；场次只认活动的
 * {@code source='solar-term'} 标记，不猜标题。</p>
 */
@Data
public class SolarTermSeckillVO {

    /** 当前节气名，如「霜降」 */
    private String termName;

    /** 季节码：SPRING / SUMMER / AUTUMN / WINTER */
    private String season;

    /** 季节汉字，用于卡片配色与「秋 · 霜降」这类展示 */
    private String seasonLabel;

    /** 当季主题，如「秋末进补」 */
    private String theme;

    /** 运营提示（页头副标题），如「霜降进补，根茎与肉禽」 */
    private String tip;

    /** 下一个节气名，用于「霜降 · 下一个 立冬」的区间感 */
    private String nextTermName;

    /** 展示主标题，如「霜降 · 秋末进补」 */
    private String displayName;

    /** 专场场次（已剔除已结束），按开始时间倒序 */
    private List<SeckillActivityVO> items;

    /** 场次数，前端据此判空给兜底文案 */
    private Integer matchedCount;
}
