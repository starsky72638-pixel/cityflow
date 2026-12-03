package com.cityflow.driver.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 候选司机视图对象 —— 跨服务传输专用。
 *
 * <p>为什么不直接返回 Driver 实体：
 * <ul>
 *   <li>trip 派单只需要 id、姓名、车牌、服务分，其余字段（phone、version、deleted）是内部数据，
 *       传出去等于把内部表结构暴露给调用方</li>
 *   <li>将来 driver 表加字段、改字段，只要这个 VO 不变，trip 就不受影响。
 *       返回实体的做法，加一列就可能让调用方反序列化失败</li>
 * </ul>
 *
 * <p>这个类不在两个服务间共享 jar，而是各自定义一份——
 * 共享 jar 会让两个服务重新耦合（改 class 要同时发布两个服务），
 * 各自定义 + 接口契约才是微服务的正确做法。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DriverCandidateVO {

    /** 司机ID，trip 派单时要写进 dispatch_record */
    private Long id;

    /** 姓名，用于推送通知文案 */
    private String name;

    /** 车牌号 */
    private String plateNo;

    /** 车型 */
    private String carModel;

    /** 服务分，trip 侧也用来排序兜底 */
    private BigDecimal serviceScore;
}
