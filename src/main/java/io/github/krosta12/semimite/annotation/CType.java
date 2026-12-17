package io.github.krosta12.semimite.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Overrides the C or C++ type that semi-mite would otherwise infer from the
 * Java type of a bound method return value or parameter.
 *
 * <p>The value is normalized ({@code const}/{@code volatile} stripped,
 * {@code &} treated as {@code *}, whitespace collapsed), then resolved through
 * the Panama ABI table ({@link java.lang.foreign.Linker#canonicalLayouts()}).
 * If it resolves to nothing, the link fails with an
 * {@link IllegalArgumentException} instead of silently producing a wrong ABI.</p>
 *
 * <p>This is a <strong>type-name override</strong>, not a value conversion.
 * The Java carrier must already match the native layout:</p>
 *
 * <ul>
 *   <li>C {@code long} on Windows is 4 bytes - use Java {@code int};</li>
 *   <li>portable 8-byte integer - use C {@code long long} with Java {@code long};</li>
 *   <li>pointer types such as {@code HANDLE} - use Java {@code MemorySegment};</li>
 *   <li>{@code size_t} - use Java {@code long} on a 64-bit JVM.</li>
 * </ul>
 *
 * <p>For a Windows-only C {@code long} parameter, for example:</p>
 *
 * <pre>{@code
 * @CType("long") int someWin32Call(@CType("long") int value);
 * }</pre>
 *
 * <p>In {@code Mite.use(...)} this annotation defines the native descriptor.
 * In {@code Mite.scan(...)} the C++ source still defines the descriptor, so the
 * annotated type must agree with the source.</p>
 *
 * <p>Only types the FFM linker can marshal are supported. {@code long double},
 * {@code __int128}, and SIMD vectors have no Panama representation; wrap them
 * in a C++ shim.</p>
 */
@Documented
@Target({ElementType.METHOD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface CType {

    /**
     * C or C++ type expression (for example, {@code "const char*"} or
     * {@code "size_t"}).
     *
     * @return the declared native type expression
     */
    String value();
}
