package com.cityflow.trip.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 乘客实体，对应 cf_trip.passenger 表。
 *
 * <p><b>注意：这张表在阶段 2 第一批【没有】迁走。</b>
 * 它本该在 cf_user 库里由 user 服务管，但现在仍留在 cf_trip，trip 直接查。
 *
 * <p>为什么允许这个不对称：passenger 只用于下单时「校验乘客存在」一个判断，
 * 解耦收益低；而 driver 要召回、排序、排除已派过的，逻辑复杂，解耦价值高。
 * 一次把所有表都拆走，结果是每个服务都得互相调用，变成分布式单体——
 * 比单体还差：既没有单体的简单，又没有微服务的好处。
 *
 * <p>阶段 2 第二批建 user 服务时，这张表迁到 cf_user，这里改成 Feign 调 user。
 */
@Data
@TableName("passenger")
public class Passenger {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    private String name;

    private String phone;

    private Integer cityId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    private Integer version;
}
