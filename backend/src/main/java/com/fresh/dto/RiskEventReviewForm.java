package com.fresh.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 风控事件人工复核表单。
 *
 * <p>结论可留空，留空时服务端写入“已人工复核”；最多 200 字。</p>
 */
@Data
public class RiskEventReviewForm {

    @Size(max = 200, message = "复核结论不能超过 200 字")
    private String conclusion;
}
