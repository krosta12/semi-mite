package io.github.krosta12.semimite.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Scanning a jar must skip broken .class files and must not keep the jar open.
 */
class MiteClientScannerJarTest {

    @TempDir
    Path tmp;

    @Test
    void jarScanSkipsBrokenClassesAndReleasesJar() throws Exception {
        Path jar = tmp.resolve("sample.jar");
        try (OutputStream out = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(out)) {
            for (String name : List.of("org/example/", "org/example/Broken.class",
                    "org/example2/", "org/example2/Other.class")) {
                jos.putNextEntry(new JarEntry(name));
                if (!name.endsWith("/")) {
                    jos.write(new byte[]{0, 1, 2});
                }
                jos.closeEntry();
            }
        }

        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            MiteClientRegistry registry = new MiteClientScanner().scan("org.example");
            assertTrue(registry.getClients().isEmpty(), "broken classes have be skipped");
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }

        assertDoesNotThrow(() -> Files.delete(jar));
    }
}
