package com.fundload.config;

import com.fundload.domain.Money;
import com.fundload.domain.VelocityLimits;
import com.fundload.domain.rule.VelocityPolicy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(VelocityLimitProperties.class)
public class VelocityConfiguration {

    @Bean
    VelocityLimits velocityLimits(VelocityLimitProperties properties) {
        return new VelocityLimits(
                Money.ofCents(properties.getDailyAmountLimitCents()),
                Money.ofCents(properties.getWeeklyAmountLimitCents()),
                properties.getDailyCountLimit());
    }

    @Bean
    VelocityPolicy velocityPolicy(VelocityLimits limits) {
        return VelocityPolicy.forLimits(limits);
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
