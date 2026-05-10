package com.example.actone;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class ActOneApplication {

    public static void main(String[] args) {
        SpringApplication.run(ActOneApplication.class, args);
    }
}
