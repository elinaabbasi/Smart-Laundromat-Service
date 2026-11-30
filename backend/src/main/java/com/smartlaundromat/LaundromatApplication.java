package com.smartlaundromat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Starts the Smart Laundromat web application.
@SpringBootApplication
public class LaundromatApplication {
    // Starts Spring Boot, which sets everything up and runs the web server.
    public static void main(String[] args) {
        SpringApplication.run(LaundromatApplication.class, args);
    }
}
