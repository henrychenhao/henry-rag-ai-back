package com.henry.rag.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

@Configuration
@MapperScan("com.henry.rag.mapper")
public class MyBatisPlusConfig {
}