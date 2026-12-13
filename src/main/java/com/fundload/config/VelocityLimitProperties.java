package com.fundload.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "velocity")
public class VelocityLimitProperties {

    private long dailyAmountLimitCents = 500_000;
    private long weeklyAmountLimitCents = 2_000_000;
    private long dailyCountLimit = 3;

    public long getDailyAmountLimitCents() {
        return dailyAmountLimitCents;
    }

    public void setDailyAmountLimitCents(long dailyAmountLimitCents) {
        this.dailyAmountLimitCents = dailyAmountLimitCents;
    }

    public long getWeeklyAmountLimitCents() {
        return weeklyAmountLimitCents;
    }

    public void setWeeklyAmountLimitCents(long weeklyAmountLimitCents) {
        this.weeklyAmountLimitCents = weeklyAmountLimitCents;
    }

    public long getDailyCountLimit() {
        return dailyCountLimit;
    }

    public void setDailyCountLimit(long dailyCountLimit) {
        this.dailyCountLimit = dailyCountLimit;
    }
}
