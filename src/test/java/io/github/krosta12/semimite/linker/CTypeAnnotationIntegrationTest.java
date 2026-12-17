package io.github.krosta12.semimite.linker;

import io.github.krosta12.semimite.annotation.CType;
import io.github.krosta12.semimite.annotation.NativeName;
import io.github.krosta12.semimite.compiler.CompilerConfig;
import io.github.krosta12.semimite.compiler.NativeCompiler;
import io.github.krosta12.semimite.linker.NativeLibraryLinker.LinkedLibrary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that the binding annotations only override names:
 *
 * <ul>
 *   <li>{@code @NativeName} changes the exported symbol that is looked up;</li>
 *   <li>{@code @CType} changes the C type used for the descriptor;</li>
 *   <li>the Java carrier must match that descriptor - no value conversion is
 *       inserted by {@code @CType};</li>
 *   <li>an unsupported explicit type fails at link time.</li>
 * </ul>
 */
class CTypeAnnotationIntegrationTest {

    public interface NamedClient {
        @NativeName("renamed_int_add")
        int add(int a, int b);
    }

    public interface StringClient {
        @CType("const char*")
        String echo(@CType("const char*") String value);
    }

    public interface SizeClient {
        @CType("size_t")
        long add_size(@CType("size_t") long a, @CType("size_t") long b);
    }

    public interface WinLongClient {
        @CType("long")
        int add_win_long(@CType("long") int a, @CType("long") int b);
    }

    public interface BadCTypeClient {
        @CType("nonsense")
        long renamed_int_add(@CType("nonsense") long a, @CType("nonsense") long b);
    }

    static boolean compilerAvailable() {
        String path = System.getenv("PATH");
        if (path == null) return false;
        boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
        for (String dir : path.split(File.pathSeparator)) {
            if (new File(dir, win ? "g++.exe" : "g++").isFile()) return true;
            if (new File(dir, win ? "clang++.exe" : "clang++").isFile()) return true;
        }
        return false;
    }

    private Path compileLibrary(Path tempDir) throws Exception {
        Path scripts = tempDir.resolve("cppScripts");
        Files.createDirectories(scripts);
        Path cpp = scripts.resolve("ctype.cpp");
        Files.writeString(cpp, """
                #include <cstddef>

                extern "C" {

                // @mite
                int renamed_int_add(int a, int b) {
                    return a + b;
                }

                // @mite
                const char* echo(const char* value) {
                    return value;
                }

                // @mite
                size_t add_size(size_t a, size_t b) {
                    return a + b;
                }

                // @mite
                long add_win_long(long a, long b) {
                    return a + b;
                }

                }
                """);

        CompilerConfig config = new CompilerConfig(
                scripts,
                tempDir.resolve(".mite-cache"),
                null,
                List.of("-O2"),
                (int) java.lang.foreign.ValueLayout.ADDRESS.byteSize());

        return new NativeCompiler().compile(List.of(cpp), config, "ctype-lib");
    }

    @Test
    @EnabledIf("compilerAvailable")
    void nativeNameAndCTypeOnlyChangeNames(@TempDir(cleanup = CleanupMode.ON_SUCCESS) Path tempDir)
            throws Exception {
        Path library = compileLibrary(tempDir);

        try (LinkedLibrary linked = new PrebuiltLibraryLinker().link(library,
                List.of(NamedClient.class, StringClient.class, SizeClient.class, WinLongClient.class))) {

            ManagedLibrary managed = new ManagedLibrary(linked);
            MiteClientProxyFactory factory = new MiteClientProxyFactory();

            NamedClient named = factory.create(NamedClient.class, managed);
            assertEquals(5, named.add(2, 3),
                    "@NativeName must resolve renamed_int_add");

            StringClient strings = factory.create(StringClient.class, managed);
            assertEquals("hello", strings.echo("hello"),
                    "@CType(\"const char*\") must keep String marshalling");

            if (java.lang.foreign.ValueLayout.ADDRESS.byteSize() == 8) {
                SizeClient sizes = factory.create(SizeClient.class, managed);
                assertEquals(5L, sizes.add_size(2L, 3L),
                        "64-bit size_t is an 8-byte unsigned integer");
            }
        }
    }

    @Test
    @EnabledIf("compilerAvailable")
    @EnabledOnOs(OS.WINDOWS)
    void cTypeLongUsesJavaIntCarrierOnWindows(@TempDir(cleanup = CleanupMode.ON_SUCCESS) Path tempDir)
            throws Exception {
        Path library = compileLibrary(tempDir);

        try (LinkedLibrary linked = new PrebuiltLibraryLinker().link(library, List.of(WinLongClient.class))) {
            ManagedLibrary managed = new ManagedLibrary(linked);
            WinLongClient client = new MiteClientProxyFactory().create(WinLongClient.class, managed);

            assertEquals(5, client.add_win_long(2, 3),
                    "Windows C long is 4 bytes, so the Java carrier must be int");
        }
    }

    @Test
    @EnabledIf("compilerAvailable")
    void unsupportedCTypeFailsAtLinkTime(@TempDir(cleanup = CleanupMode.ON_SUCCESS) Path tempDir)
            throws Exception {
        Path library = compileLibrary(tempDir);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> new PrebuiltLibraryLinker().link(library, List.of(BadCTypeClient.class)));

        assertTrue(ex.getMessage().contains("Unsupported cpp type: nonsense"), ex.getMessage());
    }
}
