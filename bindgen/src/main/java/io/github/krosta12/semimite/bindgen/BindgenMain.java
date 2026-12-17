package io.github.krosta12.semimite.bindgen;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

/**
 * Command-line entry point. Exit codes: 0 = ok (warnings do not change it),
 * 1 = I/O error (e.g. header not readable), 2 = wrong arguments.
 */
public final class BindgenMain {

    private static final String USAGE = """
            Usage: bindgen --header <api.h> --output <dir> [options]

              --header <path>      C header to read (required)
              --output <dir>       directory for generated sources (required);
                                   files go to <dir>/<package path>/
              --package <name>     Java package (default: generated)
              --interface <Name>   @MiteClient interface name (default: <HeaderName>Api)
              --target <abi>       windows | posix (default: the OS running the generator);
                                   only changes how C long is mapped
              --help, -h           show this help
            """;

    private BindgenMain() {
    }

    /** Wrong arguments. Printed without a stack trace. */
    private static final class UsageException extends RuntimeException {
        UsageException(String message) {
            super(message);
        }
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    /** Runs the tool. Separate from {@link #main} so tests do not exit the JVM. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        try {
            return execute(args, out, err);
        } catch (UsageException e) {
            err.println("error: " + e.getMessage());
            err.print(USAGE);
            return 2;
        } catch (IOException e) {
            err.println("error: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        }
    }

    private static int execute(String[] args, PrintStream out, PrintStream err) throws IOException {
        Path header = null;
        Path output = null;
        String packageName = "generated";
        String interfaceName = null;
        boolean windows = BindgenOptions.hostIsWindows();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--help", "-h" -> {
                    out.print(USAGE);
                    return 0;
                }
                case "--header" -> header = Path.of(value(args, ++i, "--header"));
                case "--output" -> output = Path.of(value(args, ++i, "--output"));
                case "--package" -> packageName = value(args, ++i, "--package");
                case "--interface" -> interfaceName = value(args, ++i, "--interface");
                case "--target" -> windows = parseTarget(value(args, ++i, "--target"));
                default -> throw new UsageException("unknown option: " + args[i]);
            }
        }
        if (header == null || output == null) {
            throw new UsageException("--header and --output are required");
        }
        if (interfaceName == null) {
            interfaceName = BindgenOptions.defaultInterfaceName(header.getFileName().toString());
        }

        BindgenOptions options;
        try {
            options = new BindgenOptions(packageName, interfaceName, windows);
        } catch (IllegalArgumentException e) {
            throw new UsageException(e.getMessage());
        }

        SimpleCHeaderParser.Result parsed = new SimpleCHeaderParser().parse(header);
        JavaBindingGenerator.Generation generated = new JavaBindingGenerator(options).generate(parsed.header());

        Path directory = output.resolve(packageName.replace('.', '/'));
        Files.createDirectories(directory);
        for (Map.Entry<String, String> file : generated.files().entrySet()) {
            Path target = directory.resolve(file.getKey());
            Files.writeString(target, file.getValue(), StandardCharsets.UTF_8);
            out.println("generated " + target);
        }
        parsed.warnings().forEach(warning -> err.println("parser: " + warning));
        generated.warnings().forEach(warning -> err.println("generator: " + warning));
        return 0;
    }

    private static String value(String[] args, int index, String option) {
        if (index >= args.length) {
            throw new UsageException("missing value for " + option);
        }
        return args[index];
    }

    private static boolean parseTarget(String target) {
        return switch (target.toLowerCase(Locale.ROOT)) {
            case "windows" -> true;
            case "posix", "linux", "macos" -> false;
            default -> throw new UsageException("unknown --target " + target + " (expected windows or posix)");
        };
    }
}
