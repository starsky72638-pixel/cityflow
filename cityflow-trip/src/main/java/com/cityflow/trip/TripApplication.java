package com.cityflow.trip;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 行程订单服务，端口 8085。
 *
 * <p>从阶段 1 的单体里搬过来的核心业务，改动有两处：
 * <ol>
 *   <li>数据源仍是 cf_trip（订单、派单、流水、乘客都在这）</li>
 *   <li>派单时的「查候选司机」从直接查表改为 Feign 调 cityflow-driver</li>
 * </ol>
 *
 * <p>@EnableFeignClients 不加的话，@FeignClient 接口不会被注册成 Bean，
 * 启动时报 No qualifying bean of type 'DriverClient'。
 * 而且这个报错指向的是注入处，不是接口本身，容易被误导。
 */
@SpringBootApplication
@MapperScan("com.cityflow.trip.mapper")
@EnableFeignClients
@EnableScheduling
public class TripApplication {

    public static void main(String[] args) {
        SpringApplication.run(TripApplication.class, args);
    }
}
