package com.fresh.common;

/**
 * 风控拒绝异常：在业务事务内只做「拒绝」决策，不落审计。
 *
 * <p>携带拦截审计所需的场景 / 主体 / 规则 / 证据，由控制器在业务事务回滚、
 * 数据库连接归还之后，用单连接（{@code recordRejectRequired}，REQUIRED）补写
 * REJECT 事件。这样既保证拦截证据能在回滚后留库，又避免 {@code REQUIRES_NEW}
 * 让每个拒绝请求同时占用两条连接、高并发下抽干 Hikari 连接池。</p>
 */
public class RiskRejectException extends BizException {

    private final String scene;
    private final String subjectType;
    private final String subjectId;
    private final String ruleCode;
    private final String evidence;

    public RiskRejectException(String message, String scene, String subjectType,
                               String subjectId, String ruleCode, String evidence) {
        super(message);
        this.scene = scene;
        this.subjectType = subjectType;
        this.subjectId = subjectId;
        this.ruleCode = ruleCode;
        this.evidence = evidence;
    }

    public String getScene() {
        return scene;
    }

    public String getSubjectType() {
        return subjectType;
    }

    public String getSubjectId() {
        return subjectId;
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public String getEvidence() {
        return evidence;
    }
}
