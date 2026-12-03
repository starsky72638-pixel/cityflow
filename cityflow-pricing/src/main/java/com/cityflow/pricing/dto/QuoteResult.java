package com.cityflow.pricing.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 算钱结果，带明细。
 *
 * <p>为什么返回四段而不是一个总额：账单要能给乘客展示
 * 「起步价 13.00 + 里程费 13.75 + 时长费 10.00 = 36.75」，
 * 只返回 36.75 的话这个拆分信息就永久丢了，事后查「为什么收这么多」无从查起。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class QuoteResult {

    /** 命中的规则ID，排查时能确认用的是哪版规则 */
    private Long ruleId;

    /** 起步价 */
    private BigDecimal baseFare;

    /** 里程费（超出起步里程部分） */
    private BigDecimal distanceFare;

    /** 时长费 */
    private BigDecimal timeFare;

    /** 合计 */
    private BigDecimal totalFare;
}
