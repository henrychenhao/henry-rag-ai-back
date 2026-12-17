package com.henry.rag;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HenryRagAiApplication {

    public static void main(String[] args) {
        SpringApplication.run(HenryRagAiApplication.class, args);
    }

}
