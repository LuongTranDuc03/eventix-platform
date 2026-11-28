package com.eventix;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class EventixApplication {
    public static void main(String[] args) {
        SpringApplication.run(EventixApplication.class, args);
    }
}
