package com.cityflow.trip.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 算钱结果（trip 侧自定义）。
 *
 * <p>trip 只用 {@code totalFare} 写进订单，但明细也一并保留——
 * 将来账单要展示拆分项，而且出问题时能立刻看出是哪一项异常。
 */
@Data
public class QuoteResult {

    private Long ruleId;

    private BigDecimal baseFare;

    private BigDecimal distanceFare;

    private BigDecimal timeFare;

    private BigDecimal totalFare;
}
