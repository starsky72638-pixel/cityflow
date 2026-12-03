package com.cityflow.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * API 网关，端口 8080 —— 整个系统对内对外的分界线。
 *
 * <p>对外：只有 8080 这一个入口，路径形如 /api/trips/**、/api/drivers/**。
 * 对内：转发到 cityflow-trip:8085、cityflow-driver:8082，并剥掉 /api 前缀。
 *
 * <p>这样拆服务对调用方是透明的——阶段 1 单体的所有请求，
 * 把端口从 8085 换回 8080，路径一个字符都不用改。
 *
 * <p>不需要写 @EnableDiscoveryClient：网关通过 spring-cloud-starter-netflix-eureka-client
 * 自动完成注册与发现，lb:// 协议由 loadbalancer 解析。
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
