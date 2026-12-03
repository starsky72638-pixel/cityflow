package com.cityflow.app.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 插件配置。
 *
 * <p>为什么必须有这个类：实体上写了 {@code @Version} 不等于乐观锁生效。
 * 没注册 OptimisticLockerInnerInterceptor 时，update 语句不会带
 * {@code version = ?} 条件、也不会自增 version，而且【完全不报错】——
 * 这就是"配错了静默失效"的典型，等到并发压测发现数据被覆盖才回头查。
 *
 * <p>本阶段只注册乐观锁。分页插件（PaginationInnerInterceptor）等
 * 真正有分页查询需求时再加，现在加了是空转。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        return interceptor;
    }
}
