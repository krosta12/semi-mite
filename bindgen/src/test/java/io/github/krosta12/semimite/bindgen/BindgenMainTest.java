package io.github.krosta12.semimite.bindgen;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BindgenMainTest {

    private record Outcome(int code, String out, String err) {
    }

    private static Outcome run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = BindgenMain.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Outcome(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static Path header(String text) throws Exception {
        Path dir = Files.createTempDirectory("bindgen-cli");
        Path header = dir.resolve("my_lib.h");
        Files.writeString(header, text);
        return header;
    }

    @Test
    void writesFilesIntoThePackageDirectory() throws Exception {
        Path header = header("int add(int a, int b);\n#define X 1\n");
        Path out = Files.createTempDirectory("bindgen-out");
        Outcome outcome = run("--header", header.toString(), "--output", out.toString(),
                "--package", "com.example.api", "--target", "windows");
        assertEquals(0, outcome.code, outcome.err);
        Path generated = out.resolve("com/example/api/MyLibApi.java");
        assertTrue(Files.exists(generated), outcome.out);
        assertTrue(Files.readString(generated).startsWith("package com.example.api;"));
        assertTrue(outcome.err.contains("parser: 1 preprocessor"), outcome.err);
    }

    @Test
    void explicitInterfaceNameWins() throws Exception {
        Path out = Files.createTempDirectory("bindgen-out");
        Outcome outcome = run("--header", header("int f(void);").toString(), "--output", out.toString(), "--interface", "Native");
        assertEquals(0, outcome.code, outcome.err);
        assertTrue(Files.exists(out.resolve("generated/Native.java")));
    }

    @Test
    void usageErrorsExitWithTwoAndPrintUsageWithoutStackTrace() throws Exception {
        for (String[] args : new String[][]{
                {"--bogus"},
                {"--header", "x.h"},
                {"--header"},
                {"--header", "x.h", "--output", "o", "--target", "amiga"},
                {"--header", "x.h", "--output", "o", "--package", "not a package"},
                {"--header", "x.h", "--output", "o", "--interface", "class"},
                {"--header", "x.h", "--output", "o", "--pointer-size", "8"}}) {
            Outcome outcome = run(args);
            assertEquals(2, outcome.code, String.join(" ", args) + " -> " + outcome.err);
            assertTrue(outcome.err.startsWith("error: "), outcome.err);
            assertTrue(outcome.err.contains("Usage:"), outcome.err);
            assertTrue(!outcome.err.contains("\tat "), outcome.err);
        }
    }

    @Test
    void missingHeaderIsAnIoErrorWithoutStackTrace() throws Exception {
        Outcome outcome = run("--header", "does-not-exist.h", "--output", Files.createTempDirectory("o").toString());
        assertEquals(1, outcome.code);
        assertTrue(outcome.err.startsWith("error: NoSuchFileException"), outcome.err);
        assertTrue(!outcome.err.contains("\tat "), outcome.err);
    }

    @Test
    void helpPrintsUsageAndSucceeds() {
        Outcome outcome = run("--help");
        assertEquals(0, outcome.code);
        assertTrue(outcome.out.contains("--target"), outcome.out);
    }
}
