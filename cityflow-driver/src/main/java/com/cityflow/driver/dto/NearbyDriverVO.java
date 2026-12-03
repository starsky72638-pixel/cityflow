package com.cityflow.driver.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 附近司机 —— 比 DriverCandidateVO 多两个字段：距离和状态。
 *
 * <p>distanceM 由 Redis GEO 直接算出（GEOSEARCH ... WITHDIST），
 * 不走应用层计算——把算距离这件事推给存储层，是 GEO 的核心价值。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class NearbyDriverVO {

    private Long driverId;

    private String name;

    private String plateNo;

    private String carModel;

    private BigDecimal serviceScore;

    /** 0 离线 / 1 空闲 / 2 服务中，用来过滤不可派的司机 */
    private Integer status;

    /** 距查询中心的距离（米），由 Redis 返回，不是应用算的 */
    private Double distanceM;
}
