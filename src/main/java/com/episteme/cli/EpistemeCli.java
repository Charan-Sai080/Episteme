package com.episteme.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;

/**
 * The main entry point for the Episteme Orchestration Engine CLI.
 * This class registers the available graph and dependency commands.
 */
@Command(
    name = "episteme",
    mixinStandardHelpOptions = true,
    version = "1.1.0",
    description = "Episteme: AI Codebase Orchestration & Knowledge Graph Engine",
    subcommands = { IndexCommand.class, ServeCommand.class, ExportCommand.class, DependenciesCommand.class }
)
public class EpistemeCli implements Callable<Integer> {

    public static void main(String[] args) {
        // Use the process descriptor directly so PrintWriter can detect errors such as a closed pipe.
        var output = new PrintWriter(new OutputStreamWriter(
                new FileOutputStream(FileDescriptor.out), StandardCharsets.UTF_8), true);
        int exitCode = new CommandLine(new EpistemeCli()).setOut(output).execute(args);
        System.exit(exitCode);
    }

    @Override
    public Integer call() {
        System.out.println("Episteme Engine Initialized.");
        System.out.println("Use --help to see available commands.");
        return 0;
    }
}
