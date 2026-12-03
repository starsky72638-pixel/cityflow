package com.cityflow.pricing;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 计价服务，端口 8086。
 *
 * <p>职责只有一件：给定城市、距离、时长，算出费用明细。
 * 不碰订单、司机、支付——那些是别人的边界。
 *
 * <p>规则存 cf_pricing.pricing_rule 表，改价不用改代码、不用重启。
 * 代价是每次算钱都要查一次库，阶段 3 加 Redis 缓存解决。
 */
@SpringBootApplication
@MapperScan("com.cityflow.pricing.mapper")
public class PricingApplication {

    public static void main(String[] args) {
        SpringApplication.run(PricingApplication.class, args);
    }
}
