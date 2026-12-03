package com.cityflow.app.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.cityflow.app.entity.Driver;
import com.cityflow.app.mapper.DriverMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 司机查询接口 —— 阶段 1 的 MyBatis-Plus 最小验证入口。
 *
 * <p>本类不做业务逻辑，只把请求转成一次查询，用来确认
 * Controller → Mapper → MySQL → JSON 这条链路完整可用。
 *
 * <p>没有 Service 层是刻意的：现在 Service 只会是空转发，等写下单接口、
 * 出现真正的业务规则（状态机、事务）时再抽出来，那时它才有存在意义。
 *
 * <p>阶段 2 拆服务时，本类整体迁移到 driver-service，路径由 /api/drivers 改为 /drivers
 * （/api 前缀届时统一由网关剥离）。
 */
@RestController
@RequestMapping("/api/drivers")
@RequiredArgsConstructor
public class DriverController {

    private final DriverMapper driverMapper;

    /**
     * GET /api/drivers               查全部司机（当前 10 条）
     * GET /api/drivers?online=true   只查空闲司机（当前 7 条）
     *
     * <p>{@code eq(condition, column, value)} 的第一个参数为 false 时不会拼接该条件，
     * 所以 online 不传、传 false 都是"不加 status 过滤"，不会变成 status = 0 查出离线司机。
     */
    @GetMapping
    public List<Driver> list(@RequestParam(required = false) Boolean online) {
        LambdaQueryWrapper<Driver> query = Wrappers.<Driver>lambdaQuery()
                .eq(Boolean.TRUE.equals(online), Driver::getStatus, 1)
                .orderByAsc(Driver::getId);
        return driverMapper.selectList(query);
    }
}
