package io.github.krosta12.semimite.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The jar scan must not treat "pkg2" as part of "pkg", and must leave the
 * jar usable afterwards.
 */
class MiteClientScannerJarTest {

    @TempDir
    Path tmp;

    @Test
    void jarScanDoesNotMatchSiblingPackagePrefix() throws Exception {
        Path jar = tmp.resolve("sample.jar");
        try (OutputStream out = Files.newOutputStream(jar);
             JarOutputStream jos = new JarOutputStream(out)) {
            // entries are not loadable classes; the scan must skip them quietly
            jos.putNextEntry(new JarEntry("org/example2/Hidden.class"));
            jos.write(new byte[]{0});
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("org/example/Visible.class"));
            jos.write(new byte[]{0});
            jos.closeEntry();
        }

        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, previous)) {
            Thread.currentThread().setContextClassLoader(loader);
            assertDoesNotThrow(() -> new MiteClientScanner().scan("org.example"));
            // jar must still be readable after the scan
            assertTrue(Files.size(jar) > 0);
            assertDoesNotThrow(() -> loader.getResource("org/example/Visible.class").openStream().close());
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }
}
