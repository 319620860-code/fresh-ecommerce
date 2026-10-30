package com.fresh.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * AI 问答入参：question 必填；entry / productId / orderNo 是上下文（对标盒马 AIAsk
 * 的「入口来源 + 商品卡/订单上下文」设计）；sessionId / questionId 用于会话串联与埋点。
 */
public class AiAskForm {

    @NotBlank(message = "请先输入你的问题")
    @Size(max = 200, message = "问题最多 200 字")
    private String question;

    /** 入口来源：product_detail / order_detail / home / chat（自述，仅回显与埋点） */
    @Size(max = 32, message = "entry 过长")
    private String entry;

    private Long productId;

    @Size(max = 64, message = "orderNo 过长")
    private String orderNo;

    @Size(max = 64, message = "sessionId 过长")
    private String sessionId;

    @Size(max = 64, message = "questionId 过长")
    private String questionId;

    public String getQuestion() {
        return question;
    }

    public void setQuestion(String question) {
        this.question = question;
    }

    public String getEntry() {
        return entry;
    }

    public void setEntry(String entry) {
        this.entry = entry;
    }

    public Long getProductId() {
        return productId;
    }

    public void setProductId(Long productId) {
        this.productId = productId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public String getQuestionId() {
        return questionId;
    }

    public void setQuestionId(String questionId) {
        this.questionId = questionId;
    }
}
