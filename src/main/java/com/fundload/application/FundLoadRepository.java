package com.fundload.application;

import com.fundload.domain.LoadDecision;
import com.fundload.domain.LoadRequest;
import com.fundload.domain.VelocitySnapshot;
import com.fundload.domain.VelocityWindow;

import java.time.Instant;

public interface FundLoadRepository {

    boolean exists(String customerId, String loadId);

    VelocitySnapshot snapshot(String customerId, VelocityWindow day, VelocityWindow week);

    void insert(LoadRequest request, LoadDecision decision, Instant processedAt);
}
