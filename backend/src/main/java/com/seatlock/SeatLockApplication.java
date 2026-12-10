package com.seatlock;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@OpenAPIDefinition(info = @Info(title = "SeatLock API", version = "v1",
        description = "Event inventory, temporary seat holds, bookings, and live seat updates."))
public class SeatLockApplication {
    public static void main(String[] args) {
        // The PostgreSQL driver sends the JVM time zone when opening a connection.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(SeatLockApplication.class, args);
    }
}
