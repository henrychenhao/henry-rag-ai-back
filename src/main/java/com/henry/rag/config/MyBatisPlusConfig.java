package com.henry.rag.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@MapperScan("com.henry.rag.mapper")
public class MyBatisPlusConfig {

    /**
     * 分页拦截器：拦截带 IPage 参数的查询，自动改写 SQL 追加 LIMIT 并执行 count。
     * 根治此前全工程假分页——无拦截器时 page() 全量返回、total 恒 0，
     * 各 Controller 靠 setTotal(records.size()) 在全量返回下凑巧算对总数。
     * 与 PageHelper 共存无冲突：PageHelper 走 startPage + 自定义 SQL（参数不含 IPage），本拦截器不介入。
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        return interceptor;
    }
}
