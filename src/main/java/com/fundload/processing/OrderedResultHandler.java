package com.fundload.processing;

import com.fundload.application.ProcessingResult;

@FunctionalInterface
public interface OrderedResultHandler {
    /** Called once per admitted request, including duplicate and zero-value skips. */
    void handle(long sequence, ProcessingResult result) throws Exception;
}
