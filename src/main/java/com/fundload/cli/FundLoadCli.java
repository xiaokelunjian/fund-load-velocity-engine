package com.fundload.cli;

import com.fundload.FundLoadApplication;
import com.fundload.application.FundLoadService;
import com.fundload.application.ProcessingResult;
import com.fundload.domain.LoadDecision;
import com.fundload.domain.LoadRequest;
import com.fundload.observability.ProcessingStatistics;
import com.fundload.processing.OrderedProcessingPipeline;
import com.fundload.processing.ProcessingPipelineException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ConfigurableApplicationContext;
import picocli.CommandLine;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class FundLoadCli {

    private static final Logger LOGGER = LoggerFactory.getLogger(FundLoadCli.class);
    private static final JsonMapper OUTPUT_JSON = JsonMapper.builder().build();

    private FundLoadCli() {
    }

    public static int run(String[] args, InputStream stdin, OutputStream stdout, PrintStream stderr) {
        Objects.requireNonNull(args, "args");
        Objects.requireNonNull(stdin, "stdin");
        Objects.requireNonNull(stdout, "stdout");
        Objects.requireNonNull(stderr, "stderr");

        CliOptions options = new CliOptions();
        CommandLine commandLine = new CommandLine(options);
        commandLine.setOut(new PrintWriter(new OutputStreamWriter(stdout, StandardCharsets.UTF_8), true));
        commandLine.setErr(new PrintWriter(stderr, true));
        CommandLine.ParseResult parseResult;
        try {
            parseResult = commandLine.parseArgs(args);
        } catch (CommandLine.ParameterException invalidArguments) {
            stderr.println("ERROR " + invalidArguments.getMessage());
            commandLine.usage(stderr);
            return 2;
        }

        if (parseResult.isUsageHelpRequested()) {
            commandLine.usage(commandLine.getOut());
            return 0;
        }
        if (parseResult.isVersionHelpRequested()) {
            commandLine.printVersionHelp(commandLine.getOut());
            return 0;
        }
        if (options.workers <= 0) {
            stderr.println("ERROR --workers must be a positive integer");
            return 2;
        }
        if (options.maxInFlight <= 0) {
            stderr.println("ERROR --max-in-flight must be a positive integer");
            return 2;
        }

        CliPaths paths;
        try {
            paths = validatePaths(options);
        } catch (CliPathException invalidPaths) {
            stderr.println("ERROR " + invalidPaths.getMessage());
            return 2;
        }

        CliResources resources;
        try {
            resources = CliResources.open(paths, options.input.equals("-"), stdin, stdout);
        } catch (IOException openFailure) {
            stderr.println("ERROR unable to open input or output path: " + openFailure.getMessage());
            return 2;
        }

        ProcessingStatistics statistics = new ProcessingStatistics();
        RunOutcome outcome = process(options, resources, stderr, statistics);
        int status = outcome.status();
        try {
            resources.close();
        } catch (OutputFailureException closeFailure) {
            statistics.recordOutputFailure();
            LOGGER.error("Failed to close the output stream", closeFailure);
            stderr.println("ERROR output stream failed");
            status = 1;
        } catch (IOException closeFailure) {
            statistics.recordProcessingFailure();
            LOGGER.error("Failed to close a CLI stream", closeFailure);
            stderr.println("ERROR input or output stream failed");
            status = 1;
        }
        stderr.println(statistics.summary(status == 0 ? "success" : "failure",
                outcome.queueDepthHighWater(), outcome.maximumInFlight()));
        return status;
    }

    private static RunOutcome process(CliOptions options, CliResources resources, PrintStream stderr,
                                      ProcessingStatistics statistics) {
        int status = 1;
        int maximumInFlight = 0;
        int maximumQueueDepth = 0;
        try (ConfigurableApplicationContext context = FundLoadApplication.startContext()) {
            FundLoadService service = context.getBean(FundLoadService.class);
            OrderedProcessingPipeline pipeline = new OrderedProcessingPipeline(
                    service, options.workers, options.maxInFlight,
                    (sequence, result) -> writeResult(sequence, result, resources.writer(), statistics));
            try (pipeline) {
                readAndSubmit(resources.reader(), pipeline, statistics);
                pipeline.finish();
                maximumInFlight = pipeline.maximumInFlightCount();
                flushOutput(resources.writer());
                status = 0;
            } catch (InputValidationException invalidInput) {
                statistics.recordInvalid();
                pipeline.abort(invalidInput);
                stderr.printf(Locale.ROOT, "ERROR invalid input at line %d: %s%n",
                        invalidInput.lineNumber(), invalidInput.getMessage());
                status = 3;
            } catch (OutputFailureException outputFailure) {
                statistics.recordOutputFailure();
                pipeline.abort(outputFailure);
                LOGGER.error("JSON Lines output failed", outputFailure);
                stderr.println("ERROR output failed");
                status = 1;
            } catch (IOException ioFailure) {
                statistics.recordProcessingFailure();
                pipeline.abort(ioFailure);
                LOGGER.error("JSON Lines input failed", ioFailure);
                stderr.println("ERROR input I/O failed");
                status = 1;
            } catch (ProcessingPipelineException pipelineFailure) {
                maximumInFlight = pipeline.maximumInFlightCount();
                if (pipelineFailure.getCause() instanceof OutputFailureException) {
                    statistics.recordOutputFailure();
                    stderr.println("ERROR output failed");
                } else {
                    statistics.recordProcessingFailure();
                    stderr.println("ERROR fund load processing failed");
                }
                LOGGER.error("Fund load processing pipeline failed", pipelineFailure);
                status = 1;
            } catch (RuntimeException processingFailure) {
                statistics.recordProcessingFailure();
                pipeline.abort(processingFailure);
                LOGGER.error("Fund load processing failed", processingFailure);
                stderr.println("ERROR fund load processing failed");
                status = 1;
            } finally {
                maximumInFlight = Math.max(maximumInFlight, pipeline.maximumInFlightCount());
                maximumQueueDepth = Math.max(maximumQueueDepth, pipeline.maximumQueueDepth());
            }
        } catch (RuntimeException startupFailure) {
            statistics.recordProcessingFailure();
            LOGGER.error("Application startup or shutdown failed", startupFailure);
            stderr.println("ERROR application startup or shutdown failed");
            status = 1;
        }
        return new RunOutcome(status, maximumInFlight, maximumQueueDepth);
    }

    private static void readAndSubmit(BufferedReader reader, OrderedProcessingPipeline pipeline,
                                      ProcessingStatistics statistics) throws IOException {
        JsonLineParser parser = new JsonLineParser();
        String line;
        long lineNumber = 0;
        Instant previousTimestamp = null;
        while ((line = reader.readLine()) != null) {
            lineNumber++;
            statistics.recordReceived();
            LoadRequest request = parser.parse(line, lineNumber);
            if (previousTimestamp != null && request.time().isBefore(previousTimestamp)) {
                throw new InputValidationException(lineNumber,
                        "timestamp is earlier than the preceding input record");
            }
            previousTimestamp = request.time();
            pipeline.submit(lineNumber, request);
        }
    }

    private static void writeResult(long sequence, ProcessingResult result, BufferedWriter writer,
                                    ProcessingStatistics statistics) throws IOException {
        statistics.recordResult(result);
        if (result.decision().isEmpty()) {
            return;
        }

        LoadDecision decision = result.decision().orElseThrow();
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("id", decision.id());
        output.put("customer_id", decision.customerId());
        output.put("accepted", decision.accepted());
        try {
            writer.write(OUTPUT_JSON.writeValueAsString(output));
            writer.newLine();
        } catch (JacksonException serializationFailure) {
            throw new OutputFailureException("Unable to serialize output for input line " + sequence,
                    serializationFailure);
        } catch (IOException outputFailure) {
            throw new OutputFailureException("Unable to write output for input line " + sequence, outputFailure);
        }
    }

    private static void flushOutput(BufferedWriter writer) throws OutputFailureException {
        try {
            writer.flush();
        } catch (IOException outputFailure) {
            throw new OutputFailureException("Unable to flush output", outputFailure);
        }
    }

    private static CliPaths validatePaths(CliOptions options) throws CliPathException {
        Path input = null;
        if (!options.input.equals("-")) {
            input = pathOrThrow(options.input, "input").toAbsolutePath().normalize();
            if (!Files.isRegularFile(input) || !Files.isReadable(input)) {
                throw new CliPathException("input must be an existing readable regular file");
            }
        }

        Path output = pathOrThrow(options.output, "output");
        if (output == null) {
            return new CliPaths(input, null);
        }
        output = output.toAbsolutePath().normalize();
        if (input != null && input.equals(output)) {
            throw new CliPathException("input and output paths must not refer to the same file");
        }

        Path parent = output.getParent();
        if (parent == null || !Files.isDirectory(parent) || !Files.isWritable(parent)) {
            throw new CliPathException("output parent directory must exist and be writable");
        }
        try {
            Path prospectiveOutput = parent.toRealPath().resolve(output.getFileName()).normalize();
            if (input != null) {
                Path realInput = input.toRealPath();
                if (realInput.equals(prospectiveOutput)) {
                    throw new CliPathException("input and output paths must not refer to the same file");
                }
            }
        } catch (IOException pathFailure) {
            throw new CliPathException("unable to resolve input or output path");
        }
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
            throw new CliPathException("output file already exists; refusing to overwrite it");
        }
        return new CliPaths(input, output);
    }

    private static Path pathOrThrow(String value, String field) throws CliPathException {
        if (value == null) {
            return null;
        }
        try {
            return Path.of(value);
        } catch (RuntimeException invalidPath) {
            throw new CliPathException("invalid " + field + " path");
        }
    }

    private record CliPaths(Path input, Path output) {
    }

    private record RunOutcome(int status, int maximumInFlight, int queueDepthHighWater) {
    }

    private static final class OutputFailureException extends IOException {
        private OutputFailureException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class CliPathException extends Exception {
        private CliPathException(String message) {
            super(message);
        }
    }

    private static final class CliResources implements AutoCloseable {
        private final BufferedReader reader;
        private final BufferedWriter writer;
        private final boolean ownsReader;
        private final boolean ownsWriter;

        private CliResources(BufferedReader reader, BufferedWriter writer,
                             boolean ownsReader, boolean ownsWriter) {
            this.reader = reader;
            this.writer = writer;
            this.ownsReader = ownsReader;
            this.ownsWriter = ownsWriter;
        }

        static CliResources open(CliPaths paths, boolean inputIsStdin,
                                  InputStream stdin, OutputStream stdout) throws IOException {
            BufferedReader reader = inputIsStdin
                    ? new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8))
                    : Files.newBufferedReader(paths.input(), StandardCharsets.UTF_8);
            boolean ownsReader = !inputIsStdin;
            try {
                if (paths.output() == null) {
                    return new CliResources(reader,
                            new BufferedWriter(new OutputStreamWriter(stdout, StandardCharsets.UTF_8)),
                            ownsReader, false);
                }
                BufferedWriter writer = Files.newBufferedWriter(paths.output(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return new CliResources(reader, writer, ownsReader, true);
            } catch (IOException openFailure) {
                if (ownsReader) {
                    try {
                        reader.close();
                    } catch (IOException closeFailure) {
                        openFailure.addSuppressed(closeFailure);
                    }
                }
                throw openFailure;
            }
        }

        BufferedReader reader() {
            return reader;
        }

        BufferedWriter writer() {
            return writer;
        }

        @Override
        public void close() throws IOException {
            IOException failure = null;
            if (ownsWriter) {
                try {
                    writer.close();
                } catch (IOException closeFailure) {
                    failure = new OutputFailureException("Unable to close output file", closeFailure);
                }
            }
            if (ownsReader) {
                try {
                    reader.close();
                } catch (IOException closeFailure) {
                    if (failure == null) {
                        failure = closeFailure;
                    } else {
                        failure.addSuppressed(closeFailure);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }
}
