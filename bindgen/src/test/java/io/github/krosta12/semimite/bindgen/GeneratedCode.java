package io.github.krosta12.semimite.bindgen;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Test helper: runs the whole pipeline and compiles the generated sources against annotation stubs. */
final class GeneratedCode {

    private static final Map<String, String> STUBS = Map.of(
            "io/github/krosta12/semimite/annotation/CType.java",
            "package io.github.krosta12.semimite.annotation; import java.lang.annotation.*;"
                    + " @Retention(RetentionPolicy.RUNTIME) public @interface CType { String value(); }",
            "io/github/krosta12/semimite/annotation/NativeName.java",
            "package io.github.krosta12.semimite.annotation; import java.lang.annotation.*;"
                    + " @Retention(RetentionPolicy.RUNTIME) public @interface NativeName { String value(); }",
            "io/github/krosta12/semimite/annotation/MiteStruct.java",
            "package io.github.krosta12.semimite.annotation; import java.lang.annotation.*;"
                    + " @Retention(RetentionPolicy.RUNTIME) public @interface MiteStruct { }",
            "io/github/krosta12/semimite/annotation/MiteInline.java",
            "package io.github.krosta12.semimite.annotation; import java.lang.annotation.*;"
                    + " @Retention(RetentionPolicy.RUNTIME) public @interface MiteInline { int length() default 0; }",
            "io/github/krosta12/semimite/client/MiteClient.java",
            "package io.github.krosta12.semimite.client; import java.lang.annotation.*;"
                    + " @Retention(RetentionPolicy.RUNTIME) public @interface MiteClient { }");

    private GeneratedCode() {
    }

    static JavaBindingGenerator.Generation generate(String header, boolean windows) {
        SimpleCHeaderParser.Result parsed = new SimpleCHeaderParser().parse(header);
        JavaBindingGenerator.Generation generated = new JavaBindingGenerator(
                new BindgenOptions("test.api", "TestApi", windows)).generate(parsed.header());
        List<String> warnings = new ArrayList<>(parsed.warnings());
        warnings.addAll(generated.warnings());
        return new JavaBindingGenerator.Generation(generated.files(), warnings);
    }

    /** @return compiler errors; empty when every generated file compiles */
    static List<String> compileErrors(Map<String, String> files) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        List<JavaFileObject> sources = new ArrayList<>();
        STUBS.forEach((path, text) -> sources.add(source(path, text)));
        files.forEach((name, text) -> sources.add(source("test/api/" + name, text)));

        Path out = Files.createTempDirectory("bindgen-compile");
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            List<String> options = new ArrayList<>(List.of("-d", out.toString()));
            int feature = Runtime.version().feature();
            if (feature < 22) {
                // java.lang.foreign is a preview API before JDK 22; the project itself requires 22+.
                options.addAll(List.of("--enable-preview", "-source", String.valueOf(feature)));
            }
            compiler.getTask(null, manager, diagnostics, options, null, sources).call();
        }
        List<String> errors = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                errors.add(d.getSource().getName() + ":" + d.getLineNumber() + " " + d.getMessage(null));
            }
        }
        return errors;
    }

    private static JavaFileObject source(String path, String text) {
        return new SimpleJavaFileObject(URI.create("string:///" + path), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
    }
}
