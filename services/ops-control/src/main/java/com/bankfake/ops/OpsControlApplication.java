package com.bankfake.ops;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class OpsControlApplication {

    public static void main(String[] args) {
        SpringApplication.run(OpsControlApplication.class, args);
    }
}
