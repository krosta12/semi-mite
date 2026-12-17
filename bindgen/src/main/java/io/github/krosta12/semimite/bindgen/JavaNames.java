package io.github.krosta12.semimite.bindgen;

import java.util.Set;
import java.util.regex.Pattern;

/** Turns C names into valid Java names. */
final class JavaNames {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");

    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "record", "sealed", "permits", "var", "yield", "true", "false", "null", "_");

    /** Names that would hide a type used by the generated code. */
    private static final Set<String> RESERVED_TYPES = Set.of(
            "String", "Object", "Class", "MemorySegment", "CType", "MiteClient", "MiteStruct",
            "MiteInline", "NativeName");

    /** Names of {@code Object} methods that an interface method must not reuse. */
    private static final Set<String> OBJECT_METHODS = Set.of(
            "getClass", "hashCode", "equals", "toString", "notify", "notifyAll", "wait", "clone", "finalize");

    private JavaNames() {
    }

    static boolean isIdentifier(String value) {
        return value != null && IDENTIFIER.matcher(value).matches() && !KEYWORDS.contains(value);
    }

    static boolean isQualifiedName(String value) {
        if (value == null || value.isEmpty()) return false;
        for (String part : value.split("\\.", -1)) {
            if (!isIdentifier(part)) return false;
        }
        return true;
    }

    /** {@code my_struct} becomes {@code MyStruct}. */
    static String pascal(String value) {
        StringBuilder result = new StringBuilder();
        boolean upper = true;
        for (char c : value.toCharArray()) {
            if (!Character.isLetterOrDigit(c)) {
                upper = true;
                continue;
            }
            result.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        return result.isEmpty() ? "Unnamed" : leadingLetter(result.toString());
    }

    /** {@code get_last_error} becomes {@code getLastError}, {@code MAX_SIZE} becomes {@code maxSize}. */
    static String camel(String value) {
        StringBuilder result = new StringBuilder();
        String[] parts = value.split("[^A-Za-z0-9]+");
        boolean first = true;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            String segment = part;
            if (part.length() > 1 && part.equals(part.toUpperCase())) {
                segment = part.toLowerCase();
            }
            if (first) {
                result.append(Character.toLowerCase(segment.charAt(0))).append(segment.substring(1));
                first = false;
            } else {
                result.append(Character.toUpperCase(segment.charAt(0))).append(segment.substring(1));
            }
        }
        return result.isEmpty() ? "value" : leadingLetter(result.toString());
    }

    static String type(String cName) {
        String candidate = pascal(cName);
        return RESERVED_TYPES.contains(candidate) || KEYWORDS.contains(candidate) ? candidate + "_" : candidate;
    }

    static String member(String cName) {
        String candidate = camel(cName);
        return KEYWORDS.contains(candidate) ? candidate + "_" : candidate;
    }

    static String method(String cName) {
        String candidate = member(cName);
        return OBJECT_METHODS.contains(candidate) ? candidate + "_" : candidate;
    }

    /** Enum constants keep their C name. Only bad characters and keywords are changed. */
    static String constant(String cName) {
        String candidate = leadingLetter(cName.replaceAll("[^A-Za-z0-9_$]", "_"));
        return KEYWORDS.contains(candidate) ? candidate + "_" : candidate;
    }

    private static String leadingLetter(String value) {
        return Character.isDigit(value.charAt(0)) ? "_" + value : value;
    }
}
