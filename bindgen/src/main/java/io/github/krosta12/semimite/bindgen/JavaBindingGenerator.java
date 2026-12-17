package io.github.krosta12.semimite.bindgen;

import io.github.krosta12.semimite.bindgen.CHeader.CEnum;
import io.github.krosta12.semimite.bindgen.CHeader.CField;
import io.github.krosta12.semimite.bindgen.CHeader.CFunction;
import io.github.krosta12.semimite.bindgen.CHeader.CParam;
import io.github.krosta12.semimite.bindgen.CHeader.CStruct;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Generates Java bindings from a parsed C header.
 * Uses the Mite annotations. {@code @CType} is added only when the runtime cannot
 * guess the type. Unsupported things are skipped with a warning.
 */
public final class JavaBindingGenerator {

    public record Generation(Map<String, String> files, List<String> warnings) {
    }

    private enum Context { PARAM, RETURN, FIELD }

    /** Java side of a C type. {@code javaType == null} means not supported. */
    private record TypeRef(String javaType, String cType, boolean structValue, String note) {
        static TypeRef of(String javaType, String cType) {
            return new TypeRef(javaType, cType, false, "");
        }

        static TypeRef unsupported(String note) {
            return new TypeRef(null, null, false, note);
        }

        boolean supported() {
            return javaType != null;
        }

        boolean isVoid() {
            return "void".equals(javaType);
        }
    }

    /** A C type split into parts. */
    private record Ty(String base, int stars, boolean isConst) {
        static Ty parse(String raw) {
            int stars = (int) raw.chars().filter(c -> c == '*').count();
            String text = raw.replace("*", " ");
            boolean isConst = text.matches(".*\\bconst\\b.*");
            String base = text.replaceAll("\\b(const|volatile|restrict|__restrict)\\b", " ")
                    .replaceAll("\\s+", " ").trim();
            return new Ty(base, stars, isConst);
        }
    }

    private record Prim(String javaType, String cName) {
    }

    private static final int HOST_POINTER_SIZE = "32".equals(System.getProperty("sun.arch.data.model")) ? 4 : 8;

    /** Windows type names (DWORD, HANDLE, ...). Typedefs from the header win. */
    private static final Map<String, String> BUILTIN_TYPEDEFS = Map.ofEntries(
            Map.entry("BOOL", "int"), Map.entry("BOOL32", "int"), Map.entry("HRESULT", "int"),
            Map.entry("INT", "int"), Map.entry("UINT", "unsigned int"),
            Map.entry("LONG", "long"), Map.entry("ULONG", "unsigned long"),
            Map.entry("DWORD", "unsigned int"), Map.entry("BYTE", "unsigned char"),
            Map.entry("WORD", "unsigned short"),
            Map.entry("INT8", "signed char"), Map.entry("UINT8", "unsigned char"),
            Map.entry("INT16", "short"), Map.entry("UINT16", "unsigned short"),
            Map.entry("INT32", "int"), Map.entry("UINT32", "unsigned int"),
            Map.entry("INT64", "long long"), Map.entry("UINT64", "unsigned long long"),
            Map.entry("LONGLONG", "long long"), Map.entry("ULONGLONG", "unsigned long long"),
            Map.entry("DWORD64", "unsigned long long"),
            Map.entry("SIZE_T", "size_t"), Map.entry("DWORD_PTR", "size_t"),
            Map.entry("UINT_PTR", "uintptr_t"), Map.entry("ULONG_PTR", "uintptr_t"),
            Map.entry("INT_PTR", "intptr_t"), Map.entry("LONG_PTR", "intptr_t"),
            Map.entry("HANDLE", "void*"), Map.entry("PVOID", "void*"), Map.entry("LPVOID", "void*"),
            Map.entry("LPCVOID", "const void*"), Map.entry("HWND", "void*"), Map.entry("HMODULE", "void*"),
            Map.entry("HINSTANCE", "void*"),
            Map.entry("LPSTR", "char*"), Map.entry("LPCSTR", "const char*"),
            Map.entry("LPWSTR", "wchar_t*"), Map.entry("LPCWSTR", "const wchar_t*"));

    /** Types the runtime already guesses, so {@code @CType} is not needed for them. */
    private static final Map<String, String> INFERRED_C_TYPE = Map.of(
            "byte", "char", "short", "short", "int", "int", "long", "long long",
            "float", "float", "double", "double", "boolean", "bool");

    private final BindgenOptions options;

    public JavaBindingGenerator(BindgenOptions options) {
        this.options = options;
    }

    public Generation generate(CHeader header) {
        return new Run(header).execute();
    }

    private final class Run {
        private final CHeader header;
        private final List<String> warnings = new ArrayList<>();
        private final Map<String, String> files = new LinkedHashMap<>();
        /** Lower-case file names, to catch clashes on case-insensitive file systems. */
        private final Set<String> claimedNames = new HashSet<>();
        /** Structs that will be generated. Pointers to other structs stay opaque. */
        private final Set<String> generatedStructs = new LinkedHashSet<>();

        Run(CHeader header) {
            this.header = header;
        }

        Generation execute() {
            claimedNames.add(options.interfaceName().toLowerCase(Locale.ROOT));
            selectStructs();
            for (String name : generatedStructs) {
                files.put(JavaNames.type(name) + ".java", structSource(header.structs().get(name)));
            }
            for (CEnum value : header.enums().values()) {
                String source = enumSource(value);
                if (source != null) files.put(JavaNames.type(value.name()) + ".java", source);
            }
            files.put(options.interfaceName() + ".java", interfaceSource());
            return new Generation(files, warnings);
        }

        // ------------------------------------------------------------ struct selection

        /**
         * Chooses which structs to generate. Starts with all complete structs and removes
         * those with fields that cannot be mapped, until nothing changes.
         */
        private void selectStructs() {
            for (CStruct struct : header.structs().values()) {
                if (!struct.complete()) {
                    warnings.add("struct " + struct.name() + " skipped: layout cannot be reproduced "
                            + "(bit-field, nested aggregate or unsupported member)");
                } else if (!claim(JavaNames.type(struct.name()), "struct " + struct.name())) {
                    continue;
                } else {
                    generatedStructs.add(struct.name());
                }
            }
            boolean changed = true;
            while (changed) {
                changed = false;
                for (String name : new ArrayList<>(generatedStructs)) {
                    String problem = firstProblem(header.structs().get(name));
                    if (problem != null) {
                        generatedStructs.remove(name);
                        warnings.add("struct " + name + " skipped: " + problem);
                        changed = true;
                    }
                }
            }
        }

        private boolean claim(String className, String what) {
            if (claimedNames.add(className.toLowerCase(Locale.ROOT))) return true;
            warnings.add(what + " skipped: Java name " + className + " is already used"
                    + " (the interface is called " + options.interfaceName() + "; see --interface)");
            return false;
        }

        private String firstProblem(CStruct struct) {
            for (CField field : struct.fields()) {
                FieldResult result = field(struct, field, new HashSet<>());
                if (result.error != null) return result.error;
            }
            return null;
        }

        // ------------------------------------------------------------ structs

        private record FieldResult(String line, String error) {
        }

        private FieldResult field(CStruct owner, CField field, Set<String> usedNames) {
            String name = unique(JavaNames.member(field.name()), usedNames);
            if (field.arrayLength() > 0) {
                TypeRef element = resolve(field.cType(), Context.FIELD);
                if (!element.supported() || !isPrimitive(element.javaType()) || element.isVoid()) {
                    return new FieldResult(null, "unsupported array field " + field.name() + " ("
                            + (element.supported() ? "only arrays of primitives are supported" : element.note()) + ")");
                }
                return new FieldResult("    @MiteInline(length = " + field.arrayLength() + ")\n"
                        + "    public " + element.javaType() + "[] " + name + ";", null);
            }
            TypeRef type = resolve(field.cType(), Context.FIELD);
            if (!type.supported() || type.isVoid()) {
                return new FieldResult(null, "unsupported field " + field.name() + " ("
                        + (type.supported() ? "void" : type.note()) + ")");
            }
            String prefix = type.structValue() ? "    @MiteInline\n" : "";
            return new FieldResult(prefix + "    public " + type.javaType() + " " + name + ";", null);
        }

        private String structSource(CStruct struct) {
            Set<String> usedNames = new HashSet<>();
            StringBuilder body = new StringBuilder();
            for (CField field : struct.fields()) {
                body.append(field(struct, field, usedNames).line).append('\n');
            }
            body.insert(0, "@MiteStruct\npublic class " + JavaNames.type(struct.name()) + " {\n");
            body.append("}\n");
            return withHeader(body.toString(), "io.github.krosta12.semimite.annotation.MiteStruct");
        }

        // ------------------------------------------------------------ enums

        private String enumSource(CEnum value) {
            StringBuilder constants = new StringBuilder();
            for (Map.Entry<String, Long> entry : value.constants().entrySet()) {
                String literal = intLiteral(entry.getValue());
                if (literal == null) {
                    warnings.add("enum " + value.name() + " skipped: " + entry.getKey()
                            + " does not fit in 32 bits");
                    return null;
                }
                constants.append("    public static final int ").append(JavaNames.constant(entry.getKey()))
                        .append(" = ").append(literal).append(";\n");
            }
            if (!claim(JavaNames.type(value.name()), "enum " + value.name())) return null;

            String className = JavaNames.type(value.name());
            return withHeader("public final class " + className + " {\n"
                    + constants
                    + "    private " + className + "() {\n    }\n"
                    + "}\n");
        }

        private static String intLiteral(long value) {
            if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) return Long.toString(value);
            if (value >= 0 && value <= 0xFFFFFFFFL) return "(int) 0x" + Long.toHexString(value).toUpperCase(Locale.ROOT) + "L";
            return null;
        }

        // ------------------------------------------------------------ interface

        private String interfaceSource() {
            StringBuilder body = new StringBuilder();
            body.append("@MiteClient\npublic interface ").append(options.interfaceName()).append(" {\n");

            Map<String, String> signatureByC = new HashMap<>();
            Map<String, String> cNameByJava = new HashMap<>();
            for (CFunction function : header.functions()) {
                String method = method(function);
                if (method == null) continue;
                String signature = method;
                String previous = signatureByC.get(function.name());
                if (previous != null) {
                    if (!previous.equals(signature)) {
                        warnings.add("function " + function.name() + " declared twice with different signatures; "
                                + "the first one is used");
                    }
                    continue;
                }
                String javaName = JavaNames.method(function.name());
                String owner = cNameByJava.get(javaName);
                if (owner != null) {
                    warnings.add("function " + function.name() + " skipped: Java name " + javaName
                            + " is already used by " + owner);
                    continue;
                }
                signatureByC.put(function.name(), signature);
                cNameByJava.put(javaName, function.name());
                body.append('\n').append(method).append('\n');
            }
            body.append("}\n");
            return withHeader(body.toString(),
                    "io.github.krosta12.semimite.client.MiteClient");
        }

        /** Returns the method source, or null if the function is skipped. */
        private String method(CFunction function) {
            TypeRef returned = resolve(function.returnType(), Context.RETURN);
            if (!returned.supported() || returned.structValue()) {
                warnings.add("function " + function.name() + " skipped: unsupported return type "
                        + function.returnType() + " (" + (returned.structValue() ? "struct by value" : returned.note()) + ")");
                return null;
            }

            List<String> params = new ArrayList<>();
            Set<String> usedNames = new HashSet<>();
            int index = 0;
            for (CParam param : function.params()) {
                index++;
                TypeRef type = resolve(param.type(), Context.PARAM);
                if (!type.supported() || type.structValue() || type.isVoid()) {
                    warnings.add("function " + function.name() + " skipped: unsupported parameter "
                            + (param.name().isEmpty() ? "#" + index : param.name()) + " (" + param.type() + ")"
                            + (type.supported() ? "" : ": " + type.note()));
                    return null;
                }
                String name = unique(JavaNames.member(param.name().isEmpty() ? "arg" + index : param.name()), usedNames);
                params.add(paramAnnotation(type) + type.javaType() + " " + name);
            }

            StringBuilder out = new StringBuilder();
            String javaName = JavaNames.method(function.name());
            if (!javaName.equals(function.name())) {
                out.append("    @NativeName(\"").append(escape(function.name())).append("\")\n");
            }
            if (!returned.isVoid() && isPrimitive(returned.javaType()) && differsFromInferred(returned)) {
                out.append("    @CType(\"").append(escape(returned.cType())).append("\")\n");
            }
            out.append("    ").append(returned.javaType()).append(' ').append(javaName)
                    .append('(').append(String.join(", ", params)).append(");");
            return out.toString();
        }

        /** Adds {@code @CType} to a parameter only when the runtime cannot guess it. */
        private String paramAnnotation(TypeRef type) {
            boolean needed;
            if (isPrimitive(type.javaType())) {
                needed = differsFromInferred(type);
            } else {
                // Structs and byte[] are passed as pointers only if the hint ends with '*'.
                // String, MemorySegment etc. are detected by their Java type.
                needed = !type.javaType().equals("String") && !type.javaType().equals("MemorySegment");
            }
            return needed ? "@CType(\"" + escape(type.cType()) + "\") " : "";
        }

        private boolean differsFromInferred(TypeRef type) {
            return !type.cType().equals(INFERRED_C_TYPE.get(type.javaType()));
        }

        // ------------------------------------------------------------ type resolution

        private TypeRef resolve(String rawType, Context context) {
            Ty type = expand(rawType);
            String base = type.base();
            int stars = type.stars();

            String structName = structName(base);
            if (structName != null) {
                return resolveStruct(structName, stars);
            }
            String enumName = enumName(base);
            if (enumName != null) {
                return stars == 0 ? TypeRef.of("int", "int")
                        : TypeRef.of("MemorySegment", "int" + "*".repeat(stars));
            }

            Prim primitive = primitive(base);
            if (stars == 0) {
                return primitive != null ? TypeRef.of(primitive.javaType(), primitive.cName())
                        : TypeRef.unsupported("unsupported C type " + base);
            }
            if (base.equals("char")) {
                if (stars == 1) {
                    if (context != Context.PARAM || type.isConst()) return TypeRef.of("String", "const char*");
                    return TypeRef.of("byte[]", "char*");
                }
                return TypeRef.of("MemorySegment", "char" + "*".repeat(stars));
            }
            String pointee = primitive != null ? primitive.cName() : base;
            return TypeRef.of("MemorySegment", pointee + "*".repeat(stars));
        }

        private TypeRef resolveStruct(String name, int stars) {
            boolean generated = generatedStructs.contains(name);
            String cName = generated ? JavaNames.type(name) : name;
            if (stars == 0) {
                return generated ? new TypeRef(JavaNames.type(name), cName, true, "")
                        : TypeRef.unsupported("struct " + name + " is not generated");
            }
            if (stars == 1 && generated) {
                return TypeRef.of(JavaNames.type(name), cName + "*");
            }
            return TypeRef.of("MemorySegment", cName + "*".repeat(stars));
        }

        private String structName(String base) {
            if (base.startsWith("struct ")) return base.substring("struct ".length()).trim();
            return header.structs().containsKey(base) ? base : null;
        }

        private String enumName(String base) {
            if (base.startsWith("enum ")) {
                String name = base.substring("enum ".length()).trim();
                return header.enums().containsKey(name) ? name : null;
            }
            return header.enums().containsKey(base) ? base : null;
        }

        private Ty expand(String rawType) {
            Ty type = Ty.parse(rawType);
            Set<String> seen = new HashSet<>();
            while (true) {
                String target = header.typedefs().get(type.base());
                if (target == null) target = BUILTIN_TYPEDEFS.get(type.base());
                if (target == null || !seen.add(type.base())) return type;
                Ty resolved = Ty.parse(target);
                type = new Ty(resolved.base(), resolved.stars() + type.stars(), resolved.isConst() || type.isConst());
            }
        }

        private Prim primitive(String base) {
            switch (base) {
                case "void": return new Prim("void", "void");
                case "bool": case "_Bool": return new Prim("boolean", "bool");
                case "float": return new Prim("float", "float");
                case "double": return new Prim("double", "double");
                case "int8_t": case "uint8_t": return new Prim("byte", base);
                case "int16_t": case "uint16_t": return new Prim("short", base);
                case "int32_t": case "uint32_t": return new Prim("int", base);
                case "int64_t": case "uint64_t": return new Prim("long", base);
                case "wchar_t": return new Prim(options.windows() ? "short" : "int", "wchar_t");
                case "size_t": case "ssize_t": case "ptrdiff_t": case "intptr_t": case "uintptr_t":
                    return new Prim(HOST_POINTER_SIZE == 8 ? "long" : "int", base);
                default: break;
            }

            int longs = 0;
            boolean unsigned = false;
            boolean hasChar = false;
            boolean hasShort = false;
            for (String word : base.split(" ")) {
                switch (word) {
                    case "long" -> longs++;
                    case "unsigned" -> unsigned = true;
                    case "char" -> hasChar = true;
                    case "short" -> hasShort = true;
                    case "signed", "int" -> { }
                    default -> { return null; }
                }
            }
            if (hasChar) {
                if (longs > 0 || hasShort) return null;
                return new Prim("byte", unsigned ? "unsigned char" : base.contains("signed") ? "signed char" : "char");
            }
            if (hasShort) {
                return longs > 0 ? null : new Prim("short", unsigned ? "unsigned short" : "short");
            }
            return switch (longs) {
                case 0 -> new Prim("int", unsigned ? "unsigned int" : "int");
                case 1 -> new Prim(options.windows() ? "int" : "long", unsigned ? "unsigned long" : "long");
                case 2 -> new Prim("long", unsigned ? "unsigned long long" : "long long");
                default -> null;
            };
        }

        // ------------------------------------------------------------ source assembly

        /** Adds the package line and only the imports that are used. */
        private String withHeader(String body, String... alwaysImported) {
            Set<String> imports = new TreeSet<>(List.of(alwaysImported));
            if (body.contains("@CType")) imports.add("io.github.krosta12.semimite.annotation.CType");
            if (body.contains("@MiteInline")) imports.add("io.github.krosta12.semimite.annotation.MiteInline");
            if (body.contains("@NativeName")) imports.add("io.github.krosta12.semimite.annotation.NativeName");
            if (body.matches("(?s).*\\bMemorySegment\\b.*")) imports.add("java.lang.foreign.MemorySegment");

            StringBuilder out = new StringBuilder("package " + options.packageName() + ";\n\n");
            for (String name : imports) out.append("import ").append(name).append(";\n");
            if (!imports.isEmpty()) out.append('\n');
            return out.append(body).toString();
        }
    }

    // ---------------------------------------------------------------------- helpers

    private static boolean isPrimitive(String javaType) {
        return switch (javaType) {
            case "byte", "short", "int", "long", "float", "double", "boolean", "void" -> true;
            default -> false;
        };
    }

    private static String unique(String name, Set<String> used) {
        String candidate = name;
        for (int i = 2; !used.add(candidate); i++) candidate = name + i;
        return candidate;
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
