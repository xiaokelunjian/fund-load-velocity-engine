package com.fundload.processing;

import com.fundload.application.LoadProcessor;
import com.fundload.application.ProcessingResult;
import com.fundload.domain.LoadDecision;
import com.fundload.domain.LoadRequest;
import com.fundload.domain.Money;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderedProcessingPipelineTest {

    private static final Instant TIME = Instant.parse("2024-05-08T12:00:00Z");

    @Test
    void requestsForDifferentPartitionsCanRunAtTheSameTime() throws Exception {
        CountDownLatch bothWorkersEntered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        List<Long> delivered = new ArrayList<>();
        LoadProcessor processor = request -> {
            bothWorkersEntered.countDown();
            await(release);
            return accepted(request);
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                processor, 2, 4, (sequence, result) -> delivered.add(sequence))) {
            pipeline.submit(1, request("first", "c1"));
            pipeline.submit(2, request("second", "c2"));
            assertTrue(bothWorkersEntered.await(2, TimeUnit.SECONDS),
                    "distinct customer partitions should overlap");
            release.countDown();
            pipeline.finish();
            assertEquals(List.of(1L, 2L), delivered);
            assertEquals(0, pipeline.inFlightCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void sameCustomerRequestsRemainFifoOnOnePartition() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        AtomicBoolean firstFinished = new AtomicBoolean();
        List<Long> delivered = new ArrayList<>();
        LoadProcessor processor = request -> {
            if (request.id().equals("first")) {
                firstStarted.countDown();
                await(releaseFirst);
                firstFinished.set(true);
            } else {
                assertTrue(firstFinished.get(), "second request started before the first completed");
                secondStarted.countDown();
            }
            return accepted(request);
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                processor, 2, 4, (sequence, result) -> delivered.add(sequence))) {
            pipeline.submit(1, request("first", "same-customer"));
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            pipeline.submit(2, request("second", "same-customer"));
            assertFalse(secondStarted.await(100, TimeUnit.MILLISECONDS),
                    "second same-customer request must wait for the first");
            releaseFirst.countDown();
            pipeline.finish();
            assertTrue(secondStarted.await(1, TimeUnit.SECONDS));
            assertEquals(List.of(1L, 2L), delivered);
        } finally {
            releaseFirst.countDown();
        }
    }

    @Test
    void laterPartitionCompletionDoesNotOvertakeEarlierInput() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondCompleted = new CountDownLatch(1);
        List<Long> delivered = new ArrayList<>();
        LoadProcessor processor = request -> {
            if (request.id().equals("slow")) {
                firstStarted.countDown();
                await(releaseFirst);
            } else {
                secondCompleted.countDown();
            }
            return accepted(request);
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                processor, 2, 3, (sequence, result) -> delivered.add(sequence))) {
            pipeline.submit(1, request("slow", "c1"));
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            pipeline.submit(2, request("fast", "c2"));
            assertTrue(secondCompleted.await(2, TimeUnit.SECONDS));
            assertTrue(delivered.isEmpty(), "the writer must wait for the earlier result");
            releaseFirst.countDown();
            pipeline.finish();
            assertEquals(List.of(1L, 2L), delivered);
        } finally {
            releaseFirst.countDown();
        }
    }

    @Test
    void permitRemainsHeldForCompletedResultsWaitingOnOrderedDelivery() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondCompleted = new CountDownLatch(1);
        CountDownLatch thirdSubmitted = new CountDownLatch(1);
        AtomicReference<Throwable> submitFailure = new AtomicReference<>();
        List<Long> delivered = new ArrayList<>();
        LoadProcessor processor = request -> {
            if (request.id().equals("first")) {
                firstStarted.countDown();
                await(releaseFirst);
            }
            if (request.id().equals("second")) {
                secondCompleted.countDown();
            }
            return accepted(request);
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                processor, 2, 2, (sequence, result) -> delivered.add(sequence))) {
            pipeline.submit(1, request("first", "c1"));
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            pipeline.submit(2, request("second", "c2"));
            assertTrue(secondCompleted.await(2, TimeUnit.SECONDS));

            Thread submitter = new Thread(() -> {
                try {
                    pipeline.submit(3, request("third", "c1"));
                    thirdSubmitted.countDown();
                } catch (Throwable failure) {
                    submitFailure.set(failure);
                }
            }, "third-request-submitter");
            submitter.start();
            assertFalse(thirdSubmitted.await(100, TimeUnit.MILLISECONDS),
                    "completed but unwritten work must still consume permits");
            releaseFirst.countDown();
            assertTrue(thirdSubmitted.await(2, TimeUnit.SECONDS));
            pipeline.finish();
            submitter.join(2_000);

            assertNull(submitFailure.get());
            assertTrue(pipeline.maximumInFlightCount() <= 2);
            assertEquals(0, pipeline.inFlightCount());
            assertEquals(List.of(1L, 2L, 3L), delivered);
        } finally {
            releaseFirst.countDown();
        }
    }

    @Test
    void workerFailureInterruptsOtherWorkAndFinishesWithoutHanging() throws Exception {
        CountDownLatch slowWorkerStarted = new CountDownLatch(1);
        CountDownLatch failureWorkerReady = new CountDownLatch(1);
        CountDownLatch releaseFailure = new CountDownLatch(1);
        CountDownLatch slowWorkerInterrupted = new CountDownLatch(1);
        LoadProcessor processor = request -> {
            if (request.id().equals("slow")) {
                slowWorkerStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException interrupted) {
                    slowWorkerInterrupted.countDown();
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("slow worker interrupted", interrupted);
                }
            }
            failureWorkerReady.countDown();
            await(releaseFailure);
            throw new IllegalStateException("injected worker failure");
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(processor, 2, 3,
                (sequence, result) -> { })) {
            pipeline.submit(1, request("slow", "c1"));
            assertTrue(slowWorkerStarted.await(2, TimeUnit.SECONDS));
            pipeline.submit(2, request("failure", "c2"));
            assertTrue(failureWorkerReady.await(2, TimeUnit.SECONDS));
            releaseFailure.countDown();

            ProcessingPipelineException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    ProcessingPipelineException.class, pipeline::finish);
            assertInstanceOf(IllegalStateException.class, failure.getCause());
            assertTrue(slowWorkerInterrupted.await(2, TimeUnit.SECONDS));
            assertEquals(0, pipeline.inFlightCount());
        } finally {
            releaseFailure.countDown();
        }
    }

    @Test
    void resultHandlerFailureStopsAdmissionAndReleasesOutstandingPermits() {
        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                OrderedProcessingPipelineTest::accepted, 1, 2,
                (sequence, result) -> { throw new IllegalArgumentException("writer failed"); })) {
            pipeline.submit(1, request("first", "c1"));
            ProcessingPipelineException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    ProcessingPipelineException.class, pipeline::finish);
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertEquals(0, pipeline.inFlightCount());
        }
    }

    @Test
    void duplicateAndIgnoredResultsStillAdvanceOrderedDelivery() {
        List<Long> delivered = new ArrayList<>();
        LoadProcessor processor = request -> switch (request.id()) {
            case "duplicate" -> ProcessingResult.duplicate();
            case "zero" -> ProcessingResult.ignoredZero();
            default -> accepted(request);
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                processor, 2, 2, (sequence, result) -> delivered.add(sequence))) {
            pipeline.submit(1, request("duplicate", "c1"));
            pipeline.submit(2, request("zero", "c2"));
            pipeline.submit(3, request("accepted", "c1"));
            pipeline.finish();
            assertEquals(List.of(1L, 2L, 3L), delivered);
        }
    }

    @Test
    void abortPropagatesReaderFailureAndCancelsQueuedResults() throws Exception {
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch workerInterrupted = new CountDownLatch(1);
        LoadProcessor processor = request -> {
            workerStarted.countDown();
            try {
                new CountDownLatch(1).await();
                return accepted(request);
            } catch (InterruptedException interrupted) {
                workerInterrupted.countDown();
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        };

        try (OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(processor, 1, 2,
                (sequence, result) -> { })) {
            pipeline.submit(1, request("first", "c1"));
            assertTrue(workerStarted.await(2, TimeUnit.SECONDS));
            pipeline.abort(new IllegalArgumentException("invalid input"));
            ProcessingPipelineException failure = org.junit.jupiter.api.Assertions.assertThrows(
                    ProcessingPipelineException.class, pipeline::finish);
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertTrue(workerInterrupted.await(2, TimeUnit.SECONDS));
            assertEquals(0, pipeline.inFlightCount());
        }
    }

    private static LoadRequest request(String id, String customerId) {
        return new LoadRequest(id, customerId, Money.ofCents(100), TIME);
    }

    private static ProcessingResult accepted(LoadRequest request) {
        return ProcessingResult.decision(new LoadDecision(request.id(), request.customerId(), true), List.of());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test latch");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker interrupted", interrupted);
        }
    }
}
