package com.fundload.processing;

import com.fundload.application.LoadProcessor;
import com.fundload.application.ProcessingResult;
import com.fundload.domain.LoadRequest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single-producer pipeline with per-partition FIFO processing and global ordered delivery.
 * Permits remain held until the ordered handler has handled the result.
 */
public final class OrderedProcessingPipeline implements AutoCloseable {

    private static final long ADMISSION_POLL_MILLIS = 50;
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 5;

    private final LoadProcessor processor;
    private final OrderedResultHandler resultHandler;
    private final ExecutorService[] partitions;
    private final Semaphore inFlightPermits;
    private final ArrayDeque<PendingResult> pending = new ArrayDeque<>();
    private final Object queueMonitor = new Object();
    private final AtomicReference<Throwable> firstFailure = new AtomicReference<>();
    private final AtomicInteger inFlight = new AtomicInteger();
    private final AtomicInteger maximumInFlight = new AtomicInteger();
    private final AtomicInteger maximumQueueDepth = new AtomicInteger();
    private final AtomicBoolean inputFinished = new AtomicBoolean();
    private final AtomicBoolean finishCalled = new AtomicBoolean();
    private final Thread resultThread;

    public OrderedProcessingPipeline(LoadProcessor processor, int workerCount, int maxInFlight,
                                     OrderedResultHandler resultHandler) {
        this.processor = Objects.requireNonNull(processor, "processor");
        this.resultHandler = Objects.requireNonNull(resultHandler, "resultHandler");
        if (workerCount < 1) {
            throw new IllegalArgumentException("workerCount must be positive");
        }
        if (maxInFlight < 1) {
            throw new IllegalArgumentException("maxInFlight must be positive");
        }

        this.inFlightPermits = new Semaphore(maxInFlight);
        this.partitions = new ExecutorService[workerCount];
        for (int i = 0; i < workerCount; i++) {
            this.partitions[i] = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(maxInFlight), namedThreadFactory("fund-load-worker-" + i),
                    new ThreadPoolExecutor.AbortPolicy());
        }
        this.resultThread = new Thread(this::deliverResults, "fund-load-result-writer");
        this.resultThread.start();
    }

    /**
     * Admits one request. A single producer must call this method in input order.
     * The sequence is retained for the ordered result handler and diagnostics.
     */
    public void submit(long sequence, LoadRequest request) {
        Objects.requireNonNull(request, "request");
        ensureAccepting();
        acquirePermit();
        int currentInFlight = inFlight.incrementAndGet();
        maximumInFlight.accumulateAndGet(currentInFlight, Math::max);

        Future<ProcessingResult> future;
        try {
            int partition = Math.floorMod(request.customerId().hashCode(), partitions.length);
            future = partitions[partition].submit(() -> {
                try {
                    return Objects.requireNonNull(processor.process(request), "processor result");
                } catch (RuntimeException | Error failure) {
                    fail(failure);
                    throw failure;
                }
            });
        } catch (RejectedExecutionException failure) {
            releasePermit();
            fail(failure);
            throw pipelineException();
        }

        synchronized (queueMonitor) {
            Throwable failure = firstFailure.get();
            if (failure != null || inputFinished.get()) {
                future.cancel(true);
                releasePermit();
                if (failure != null) {
                    throw pipelineException();
                }
                throw new IllegalStateException("Cannot submit after input is finished");
            }
            pending.addLast(new PendingResult(sequence, future));
            maximumQueueDepth.accumulateAndGet(pending.size(), Math::max);
            queueMonitor.notifyAll();
        }
    }

    /** Stops admission and waits until every result has been handled in input order. */
    public void finish() {
        if (!finishCalled.compareAndSet(false, true)) {
            throw new IllegalStateException("finish may only be called once");
        }
        inputFinished.set(true);
        synchronized (queueMonitor) {
            queueMonitor.notifyAll();
        }
        try {
            resultThread.join();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(interrupted);
            throw pipelineException();
        }

        if (firstFailure.get() == null) {
            shutdownNormally();
        }
        Throwable failure = firstFailure.get();
        if (failure != null) {
            throw pipelineException();
        }
    }

    /** Propagates a reader or input-validation failure to every pipeline stage. */
    public void abort(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        inputFinished.set(true);
        fail(cause);
    }

    public int inFlightCount() {
        return inFlight.get();
    }

    public int maximumInFlightCount() {
        return maximumInFlight.get();
    }

    public int maximumQueueDepth() {
        return maximumQueueDepth.get();
    }

    @Override
    public void close() {
        if (!finishCalled.get()) {
            abort(new IllegalStateException("Pipeline closed before finish"));
            try {
                resultThread.join(TimeUnit.SECONDS.toMillis(SHUTDOWN_TIMEOUT_SECONDS));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            shutdownNow();
        }
    }

    private void acquirePermit() {
        while (true) {
            ensureAccepting();
            try {
                if (inFlightPermits.tryAcquire(ADMISSION_POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(interrupted);
                throw pipelineException();
            }
        }
    }

    private void ensureAccepting() {
        Throwable failure = firstFailure.get();
        if (failure != null) {
            throw pipelineException();
        }
        if (inputFinished.get()) {
            throw new IllegalStateException("Cannot submit after input is finished");
        }
    }

    private void deliverResults() {
        PendingResult current = null;
        try {
            while (true) {
                synchronized (queueMonitor) {
                    while (pending.isEmpty() && !inputFinished.get() && firstFailure.get() == null) {
                        queueMonitor.wait();
                    }
                    if (firstFailure.get() != null) {
                        return;
                    }
                    if (pending.isEmpty() && inputFinished.get()) {
                        return;
                    }
                    current = pending.removeFirst();
                }

                ProcessingResult result = current.future().get();
                resultHandler.handle(current.sequence(), result);
                releasePermit();
                current = null;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fail(interrupted);
        } catch (ExecutionException | CancellationException failure) {
            fail(failure.getCause() == null ? failure : failure.getCause());
        } catch (Throwable failure) {
            fail(failure);
        } finally {
            if (current != null) {
                current.future().cancel(true);
                releasePermit();
            }
            releasePendingPermits();
        }
    }

    private void fail(Throwable failure) {
        if (!firstFailure.compareAndSet(null, failure)) {
            return;
        }
        inputFinished.set(true);
        shutdownNow();
        synchronized (queueMonitor) {
            for (PendingResult item : pending) {
                item.future().cancel(true);
            }
            queueMonitor.notifyAll();
        }
        if (Thread.currentThread() != resultThread) {
            resultThread.interrupt();
        }
    }

    private void releasePendingPermits() {
        List<PendingResult> abandoned = new ArrayList<>();
        synchronized (queueMonitor) {
            while (!pending.isEmpty()) {
                abandoned.add(pending.removeFirst());
            }
        }
        for (PendingResult item : abandoned) {
            item.future().cancel(true);
            releasePermit();
        }
    }

    private void releasePermit() {
        inFlight.decrementAndGet();
        inFlightPermits.release();
    }

    private void shutdownNormally() {
        for (ExecutorService partition : partitions) {
            partition.shutdown();
        }
        for (ExecutorService partition : partitions) {
            try {
                if (!partition.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    fail(new IllegalStateException("Worker partition did not stop in time"));
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail(interrupted);
                return;
            }
        }
    }

    private void shutdownNow() {
        for (ExecutorService partition : partitions) {
            partition.shutdownNow();
        }
    }

    private ProcessingPipelineException pipelineException() {
        return new ProcessingPipelineException("Fund load processing pipeline failed", firstFailure.get());
    }

    private static ThreadFactory namedThreadFactory(String name) {
        AtomicInteger threadNumber = new AtomicInteger();
        return task -> new Thread(task, name + "-" + threadNumber.incrementAndGet());
    }

    private record PendingResult(long sequence, Future<ProcessingResult> future) {
    }
}
