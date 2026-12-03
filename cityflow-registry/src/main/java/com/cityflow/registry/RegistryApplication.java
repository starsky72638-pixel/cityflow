package com.cityflow.registry;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.netflix.eureka.server.EnableEurekaServer;

/**
 * Eureka 注册中心。
 *
 * <p>整个微服务体系的第一个进程，必须最先启动。其他服务启动时会来这里注册自己，
 * 也会从这里拉取「有哪些服务、分别在哪」。
 *
 * <p>@EnableEurekaServer 一加，这个普通的 Spring Boot 应用就变成注册中心，
 * 自带一个 Web 控制台（http://localhost:8761），能直接看到哪些服务在线。
 */
@SpringBootApplication
@EnableEurekaServer
public class RegistryApplication {

    public static void main(String[] args) {
        SpringApplication.run(RegistryApplication.class, args);
    }
}
