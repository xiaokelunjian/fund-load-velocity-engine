package com.fundload.cli;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FundLoadEndToEndTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @CsvSource({"1,1", "1,2", "2,1", "2,2", "4,1", "4,2"})
    void suppliedFixtureMatchesExpectedDecisionsInOrder(int workers, int maxInFlight)
            throws Exception {
        Path input = fixture("input.txt");
        List<JsonNode> expected = parseLines(Files.readAllLines(fixture("output.txt"), StandardCharsets.UTF_8));
        Captured result = run(input, workers, maxInFlight);

        assertEquals(0, result.status());
        assertEquals(expected, parseLines(result.stdout().lines().toList()));
        assertEquals(999, expected.size());
        assertTrue(result.stderr().contains("SUMMARY status=success received=1000"));
        assertTrue(result.stderr().contains("accepted=762 declined=237 duplicates=1"));
    }

    @Test
    void seededInputProducesSameOrderedDecisionsWithSingleAndMultipleWorkers() throws Exception {
        Path input = tempDir.resolve("seeded.jsonl");
        Files.write(input, seededRecords(0x5eedL), StandardCharsets.UTF_8);

        Captured serial = run(input, 1, 1);
        Captured parallelSmallBound = run(input, 4, 2);
        Captured parallelLargerBound = run(input, 4, 16);

        assertEquals(0, serial.status());
        assertEquals(0, parallelSmallBound.status());
        assertEquals(0, parallelLargerBound.status());
        List<JsonNode> expected = parseLines(serial.stdout().lines().toList());
        assertEquals(expected, parseLines(parallelSmallBound.stdout().lines().toList()));
        assertEquals(expected, parseLines(parallelLargerBound.stdout().lines().toList()));
        assertTrue(serial.stderr().contains("received=400"));
    }

    private Captured run(Path input, int workers, int maxInFlight) {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = FundLoadCli.run(new String[]{"--input", input.toString(), "--workers", Integer.toString(workers),
                        "--max-in-flight", Integer.toString(maxInFlight)},
                System.in, stdout, new PrintStream(stderr, true, StandardCharsets.UTF_8));
        return new Captured(status, stdout.toString(StandardCharsets.UTF_8), stderr.toString(StandardCharsets.UTF_8));
    }

    private static Path fixture(String name) throws URISyntaxException {
        return Path.of(FundLoadEndToEndTest.class.getResource("/fixtures/" + name).toURI());
    }

    private static List<JsonNode> parseLines(List<String> lines) {
        return lines.stream().map(line -> {
            try {
                return JSON.readTree(line);
            } catch (Exception failure) {
                throw new AssertionError("Invalid JSON in test output: " + line, failure);
            }
        }).toList();
    }

    private static List<String> seededRecords(long seed) {
        Random random = new Random(seed);
        Map<String, List<String>> idsByCustomer = new HashMap<>();
        List<String> lines = new ArrayList<>();
        Instant start = Instant.parse("2024-05-06T00:00:00Z");
        for (int index = 0; index < 400; index++) {
            String customer = "customer-" + random.nextInt(8);
            List<String> knownIds = idsByCustomer.computeIfAbsent(customer, ignored -> new ArrayList<>());
            String id;
            if (!knownIds.isEmpty() && random.nextInt(5) == 0) {
                id = knownIds.get(random.nextInt(knownIds.size()));
            } else {
                id = "load-" + index;
                knownIds.add(id);
            }
            long cents = random.nextInt(800_001);
            String amount = "$" + cents / 100 + "." + String.format("%02d", cents % 100);
            String time = start.plusSeconds(index * 10L).toString();
            lines.add("{\"id\":\"" + id + "\",\"customer_id\":\"" + customer
                    + "\",\"load_amount\":\"" + amount + "\",\"time\":\"" + time + "\"}");
        }
        return lines;
    }

    private record Captured(int status, String stdout, String stderr) {
    }
}
