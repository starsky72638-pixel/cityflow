package com.cityflow.driver;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 司机服务，端口 8082。
 *
 * <p>数据源是 cf_driver 库（不再是 cf_trip），这是阶段 2 「一个服务一个库」的第一次落地。
 * 从此这个服务只能碰 cf_driver，trip 服务要司机数据必须调它的接口。
 *
 * <p>@EnableDiscoveryClient 在 Spring Cloud 新版本里可以省略（自动开启），
 * 但显式写上能让人一眼看出「这是个要注册的客户端」，也避免自动装配被关掉时静默失败。
 */
@SpringBootApplication
@MapperScan("com.cityflow.driver.mapper")
public class DriverApplication {

    public static void main(String[] args) {
        SpringApplication.run(DriverApplication.class, args);
    }
}
