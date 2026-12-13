package com.fundload.application;

import com.fundload.domain.LoadRequest;
import org.springframework.stereotype.Service;

import java.util.Objects;

/** Keeps zero-value no-ops outside the persistence transaction. */
@Service
public class FundLoadService implements LoadProcessor {

    private final TransactionalFundLoadProcessor processor;

    public FundLoadService(TransactionalFundLoadProcessor processor) {
        this.processor = Objects.requireNonNull(processor, "processor");
    }

    @Override
    public ProcessingResult process(LoadRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.isZeroAmount()) {
            return ProcessingResult.ignoredZero();
        }
        return processor.processPositive(request);
    }
}
