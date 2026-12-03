package com.cityflow.trip.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 候选司机 —— trip 侧自己定义的一份，对应 driver 服务返回的 JSON。
 *
 * <p><b>为什么不在两个服务间共享一个类（比如放 common 模块）：</b>
 * 共享 jar 会让两个服务重新耦合——改这个类要同时重新发布 driver 和 trip，
 * 而且两个服务的发布节奏被迫绑在一起。微服务的正确做法是
 * 「各自定义 + 接口契约（字段名和类型）对齐」，靠 JSON 通信。
 *
 * <p>Jackson 反序列化时按字段名匹配，driver 侧多返回字段（plateNo、carModel）
 * 也不影响，Spring Boot 默认忽略未知字段。
 */
@Data
public class DriverCandidateVO {

    private Long id;

    private String name;

    private String plateNo;

    private String carModel;

    private BigDecimal serviceScore;
}
