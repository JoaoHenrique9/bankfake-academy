package com.bankfake.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.core.Ordered;

// Cache fica por fora da transação: o evict ocorre após o commit do débito/crédito.
@SpringBootApplication
@EnableCaching(order = Ordered.LOWEST_PRECEDENCE - 1)
public class AccountApplication {
    public static void main(String[] args) {
        SpringApplication.run(AccountApplication.class, args);
    }
}
