package com.bankfake.chaos;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootConfiguration
@EnableAutoConfiguration
class TestApp {

    @Bean
    FakeJvmFault fakeJvmFault() {
        return new FakeJvmFault();
    }

    @RestController
    static class Endpoints {
        @PostMapping("/transfers")
        String create() { return "ok"; }

        @GetMapping("/transfers/x")
        String get() { return "ok"; }
    }

    static class FakeJvmFault implements JvmFault {
        final AtomicBoolean on = new AtomicBoolean();
        volatile Map<String, String> params = Map.of();

        @Override public String kind() { return "memory-leak"; }
        @Override public void start(Map<String, String> p) { params = p; on.set(true); }
        @Override public void stop() { on.set(false); }
        @Override public boolean active() { return on.get(); }
    }
}
