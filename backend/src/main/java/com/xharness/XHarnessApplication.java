package com.xharness;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@MapperScan("com.xharness.mapper")
@EnableScheduling
public class XHarnessApplication {
    public static void main(String[] args) {
        SpringApplication.run(XHarnessApplication.class, args);
    }
}
