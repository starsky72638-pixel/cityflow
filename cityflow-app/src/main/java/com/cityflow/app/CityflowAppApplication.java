package com.cityflow.app;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 应用启动类。
 *
 * <p>@MapperScan 指定 Mapper 接口所在包，Spring 会在启动时为这些接口生成代理实现并注册成 Bean。
 * 路径写错（比如少写 .mapper）的典型症状是启动报
 * No qualifying bean of type 'com.cityflow.app.mapper.DriverMapper'。
 *
 * <p>阶段 2 拆服务后，这个包路径会随服务一起变成 com.cityflow.{service}.mapper。
 */
@SpringBootApplication
@MapperScan("com.cityflow.app.mapper")
public class CityflowAppApplication {

    public static void main(String[] args) {
        SpringApplication.run(CityflowAppApplication.class, args);
    }
}
