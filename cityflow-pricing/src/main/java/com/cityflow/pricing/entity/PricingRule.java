package com.cityflow.pricing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 计价规则，对应 cf_pricing.pricing_rule 表。
 *
 * <p>一个城市一条启用规则。规则进库而不是写死在代码里，是为了改价不用重新发布——
 * 调价是运营动作，不该走研发的发布流程。
 */
@Data
@TableName("pricing_rule")
public class PricingRule {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 城市ID，唯一 */
    private Integer cityId;

    /** 起步价（元） */
    private BigDecimal baseFare;

    /** 起步价包含的里程（米） */
    private Integer baseDistanceM;

    /** 超出起步里程后每公里单价 */
    private BigDecimal perKmFare;

    /** 每分钟时长费 */
    private BigDecimal perMinuteFare;

    /** 1 启用 / 0 停用 */
    private Integer enabled;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    @Version
    private Integer version;
}
