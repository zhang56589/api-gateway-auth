package com.example.gateway;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * API Gateway Auth 启动类。
 *
 * <p>技术选型：Spring Cloud Gateway（仅路由/过滤器）+ JWT + Redis + MyBatis-Plus，
 * 不引入 Spring Security 全家桶，所有鉴权逻辑由自研 GlobalFilter 链实现。</p>
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@MapperScan("com.example.gateway.auth.mapper")
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
