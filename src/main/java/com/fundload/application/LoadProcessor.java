package com.fundload.application;

import com.fundload.domain.LoadRequest;

@FunctionalInterface
public interface LoadProcessor {
    ProcessingResult process(LoadRequest request);
}
