package com.codearchify;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@EnableAsync
@SpringBootApplication
public class CodeArchifyApplication {

    public static void main(String[] args) {
        SpringApplication.run(CodeArchifyApplication.class, args);
    }

}
