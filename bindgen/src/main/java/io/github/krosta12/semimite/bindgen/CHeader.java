package io.github.krosta12.semimite.bindgen;

import java.util.List;
import java.util.Map;

/** Simple model of a C header. Types are kept as C text, e.g. {@code "const char*"}. */
public record CHeader(
        Map<String, CStruct> structs,
        Map<String, CEnum> enums,
        Map<String, String> typedefs,
        List<CFunction> functions
) {

    /**
     * A C struct. {@code complete} is false if some member could not be represented
     * (bit-field, nested struct, ...). Such a struct is not generated.
     */
    public record CStruct(String name, List<CField> fields, boolean complete) {
    }

    /** A struct field. {@code arrayLength > 0} means a fixed array. */
    public record CField(String name, String cType, int arrayLength) {
        public boolean array() {
            return arrayLength > 0;
        }
    }

    /** An enum. Constants are already calculated to numbers. */
    public record CEnum(String name, Map<String, Long> constants) {
    }

    /** A C function prototype. */
    public record CFunction(String name, String returnType, List<CParam> params) {
    }

    /** A function parameter; {@code name} is empty for unnamed parameters. */
    public record CParam(String type, String name) {
    }
}
