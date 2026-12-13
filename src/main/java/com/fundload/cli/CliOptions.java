package com.fundload.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "fund-load-engine",
        description = "Evaluate chronological fund loads against customer velocity limits.",
        version = "Fund Load Velocity Engine 0.1.0")
final class CliOptions {

    @Option(names = {"-i", "--input"}, required = true,
            description = "Input JSON Lines file; use '-' to read standard input.")
    String input;

    @Option(names = {"-o", "--output"},
            description = "Output JSON Lines file. Defaults to standard output; existing files are never overwritten.")
    String output;

    @Option(names = "--workers", defaultValue = "1",
            description = "Number of customer-keyed worker partitions (default: ${DEFAULT-VALUE}).")
    int workers = 1;

    @Option(names = "--max-in-flight", defaultValue = "256",
            description = "Maximum admitted requests, including results waiting for output (default: ${DEFAULT-VALUE}).")
    int maxInFlight = 256;

    @Option(names = {"-h", "--help"}, usageHelp = true,
            description = "Print this help message and exit.")
    boolean helpRequested;

    @Option(names = {"-V", "--version"}, versionHelp = true,
            description = "Print version information and exit.")
    boolean versionRequested;
}
