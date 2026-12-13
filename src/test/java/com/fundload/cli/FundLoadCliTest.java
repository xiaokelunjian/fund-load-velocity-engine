package com.fundload.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FundLoadCliTest {

    @TempDir
    Path tempDir;

    @Test
    void helpAndVersionExitBeforeInputOrDatabaseSetup() {
        Captured help = run(new String[]{"--help"}, "");
        assertEquals(0, help.status());
        assertTrue(help.stdout().contains("Usage:"));
        assertFalse(help.stderr().contains("SUMMARY"));

        Captured version = run(new String[]{"-V"}, "");
        assertEquals(0, version.status());
        assertTrue(version.stdout().contains("Fund Load Velocity Engine 0.1.0"));
        assertFalse(version.stderr().contains("SUMMARY"));
    }

    @Test
    void invalidArgumentsAndPathsReturnTwoWithoutProcessing() throws IOException {
        Captured missingRequired = run(new String[]{}, "");
        assertEquals(2, missingRequired.status());

        Path input = tempDir.resolve("input.jsonl");
        Files.writeString(input, "{}\n", StandardCharsets.UTF_8);
        Path output = tempDir.resolve("existing.jsonl");
        Files.writeString(output, "keep me", StandardCharsets.UTF_8);

        Captured existingOutput = run(new String[]{"--input", input.toString(), "--output", output.toString()}, "");
        assertEquals(2, existingOutput.status());
        assertEquals("keep me", Files.readString(output));

        Captured samePath = run(new String[]{"--input", input.toString(), "--output", input.toString()}, "");
        assertEquals(2, samePath.status());

        Captured invalidWorker = run(new String[]{"--input", "-", "--workers", "0"}, "");
        assertEquals(2, invalidWorker.status());
    }

    @Test
    void streamsResultsToStdoutAndKeepsDiagnosticsAndSummarySeparate() {
        String input = String.join("\n",
                record("first", "$100.00", "2024-05-08T10:00:00Z"),
                record("declined", "$6000.00", "2024-05-08T10:01:00Z"),
                record("first", "$4999.00", "2024-05-08T10:02:00Z"),
                record("zero", "$0.00", "2024-05-08T10:03:00Z")) + "\n";

        Captured captured = run(new String[]{"--input", "-", "--workers", "2", "--max-in-flight", "2"}, input);

        assertEquals(0, captured.status());
        assertEquals(String.join("\n",
                "{\"id\":\"first\",\"customer_id\":\"c1\",\"accepted\":true}",
                "{\"id\":\"declined\",\"customer_id\":\"c1\",\"accepted\":false}", ""), captured.stdout());
        assertTrue(captured.stderr().contains("SUMMARY status=success received=4 accepted=1 declined=1 duplicates=1 ignored_zero=1 invalid=0"));
        assertFalse(captured.stdout().contains("SUMMARY"));
        assertFalse(captured.stdout().contains("first\",\"customer_id\":\"c1\",\"accepted\":false"));
    }

    @Test
    void invalidRecordReturnsThreeWithLineNumberAndNoBusinessDecline() {
        Captured captured = run(new String[]{"--input", "-"}, "not-json\n");

        assertEquals(3, captured.status());
        assertEquals("", captured.stdout());
        assertTrue(captured.stderr().contains("invalid input at line 1"));
        assertTrue(captured.stderr().contains("SUMMARY status=failure received=1 accepted=0 declined=0 duplicates=0 ignored_zero=0 invalid=1"));
    }

    @Test
    void writesFileOutputWithoutOverwritingAndSupportsStdinWithFileOutput() throws IOException {
        Path output = tempDir.resolve("result.jsonl");
        Captured captured = run(new String[]{"--input", "-", "--output", output.toString()},
                record("one", "$1.00", "2024-05-08T10:00:00Z") + "\n");

        assertEquals(0, captured.status());
        assertEquals("", captured.stdout());
        assertEquals("{\"id\":\"one\",\"customer_id\":\"c1\",\"accepted\":true}" + System.lineSeparator(),
                Files.readString(output));
    }

    @Test
    void reportsTimestampRegressionAsInvalidInput() {
        String input = record("later", "$1.00", "2024-05-08T10:01:00Z") + "\n"
                + record("earlier", "$1.00", "2024-05-08T10:00:00Z") + "\n";
        Captured captured = run(new String[]{"--input", "-"}, input);

        assertEquals(3, captured.status());
        assertTrue(captured.stderr().contains("invalid input at line 2"));
        assertTrue(captured.stderr().contains("received=2"));
        assertTrue(captured.stderr().contains("invalid=1"));
    }

    @Test
    void emptyInputSucceedsWithoutEmittingRecords() {
        Captured captured = run(new String[]{"--input", "-"}, "");

        assertEquals(0, captured.status());
        assertEquals("", captured.stdout());
        assertTrue(captured.stderr().contains("SUMMARY status=success received=0"));
    }

    @Test
    void reportsOutputFailureAsRuntimeFailureAndLeavesStandardStreamsOpen() {
        String input = record("one", "$1.00", "2024-05-08T10:00:00Z") + "\n";
        CloseAwareInputStream stdin = new CloseAwareInputStream(input.getBytes(StandardCharsets.UTF_8));
        CloseAwareOutputStream stdout = new CloseAwareOutputStream();
        PrintStream stderr = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        int status = FundLoadCli.run(new String[]{"--input", "-"}, stdin, stdout, stderr);

        assertEquals(0, status);
        assertFalse(stdin.closed());
        assertFalse(stdout.closed());

        OutputStream failingOutput = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("simulated output failure");
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                throw new IOException("simulated output failure");
            }
        };
        ByteArrayOutputStream errorBytes = new ByteArrayOutputStream();
        PrintStream errorStream = new PrintStream(errorBytes, true, StandardCharsets.UTF_8);
        int failedStatus = FundLoadCli.run(new String[]{"--input", "-"},
                new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), failingOutput, errorStream);
        assertEquals(1, failedStatus);
        assertTrue(errorBytes.toString(StandardCharsets.UTF_8).contains("output_failures=1"));
        assertTrue(errorBytes.toString(StandardCharsets.UTF_8).contains("processing_failures=0"));
    }

    private Captured run(String[] args, String stdinText) {
        ByteArrayOutputStream stdoutBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream stderrBytes = new ByteArrayOutputStream();
        PrintStream stderr = new PrintStream(stderrBytes, true, StandardCharsets.UTF_8);
        int status = FundLoadCli.run(args,
                new ByteArrayInputStream(stdinText.getBytes(StandardCharsets.UTF_8)),
                stdoutBytes, stderr);
        return new Captured(status, stdoutBytes.toString(StandardCharsets.UTF_8), stderrBytes.toString(StandardCharsets.UTF_8));
    }

    private static String record(String id, String amount, String timestamp) {
        return "{\"id\":\"" + id + "\",\"customer_id\":\"c1\",\"load_amount\":\"" + amount
                + "\",\"time\":\"" + timestamp + "\"}";
    }

    private record Captured(int status, String stdout, String stderr) {
    }

    private static final class CloseAwareInputStream extends ByteArrayInputStream {
        private boolean closed;

        private CloseAwareInputStream(byte[] bytes) {
            super(bytes);
        }

        @Override
        public void close() {
            closed = true;
        }

        boolean closed() {
            return closed;
        }
    }

    private static final class CloseAwareOutputStream extends ByteArrayOutputStream {
        private boolean closed;

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }

        boolean closed() {
            return closed;
        }
    }
}
