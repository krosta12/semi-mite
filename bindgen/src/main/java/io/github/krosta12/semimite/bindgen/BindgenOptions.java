package io.github.krosta12.semimite.bindgen;

import java.util.Locale;

/**
 * Generator options.
 *
 * @param packageName   Java package of the generated files
 * @param interfaceName name of the generated {@code @MiteClient} interface
 * @param windows       true = Windows (C {@code long} is 4 bytes), false = Linux/macOS (8 bytes)
 */
public record BindgenOptions(String packageName, String interfaceName, boolean windows) {

    public BindgenOptions {
        if (!JavaNames.isQualifiedName(packageName)) {
            throw new IllegalArgumentException("packageName is not a valid Java package: " + packageName);
        }
        if (!JavaNames.isIdentifier(interfaceName)) {
            throw new IllegalArgumentException("interfaceName is not a valid Java identifier: " + interfaceName);
        }
    }

    /** True when this program runs on Windows. */
    public static boolean hostIsWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** Default interface name: {@code demo.h} gives {@code DemoApi}, {@code my_api.h} gives {@code MyApi}. */
    public static String defaultInterfaceName(String headerFile) {
        String base = headerFile.replaceAll(".*[/\\\\]", "").replaceAll("\\.[^.]*$", "");
        String name = base.isEmpty() ? "Native" : JavaNames.pascal(base);
        return name.toLowerCase(Locale.ROOT).endsWith("api") ? name : name + "Api";
    }
}
