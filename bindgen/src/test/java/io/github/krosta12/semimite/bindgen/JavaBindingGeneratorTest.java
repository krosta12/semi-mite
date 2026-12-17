package io.github.krosta12.semimite.bindgen;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaBindingGeneratorTest {

    private static final String DEMO = """
            typedef unsigned long DWORD;
            typedef void* HANDLE;
            typedef struct Point { int x; int y; } Point;
            typedef struct Rect { Point min; Point max; DWORD flags; } Rect;
            typedef enum Color { RED, GREEN = 5 } Color;
            int add(int a, int b);
            DWORD get_last_error(void);
            HANDLE open_device(const char* name);
            Point* make_point(int x, int y);
            void set_rect(Rect* rect);
            """;

    private static String file(JavaBindingGenerator.Generation generation, String name) {
        String source = generation.files().get(name);
        assertTrue(source != null, name + " was not generated: " + generation.files().keySet());
        return source;
    }

    private static void assertCompiles(JavaBindingGenerator.Generation generation) throws Exception {
        List<String> errors = GeneratedCode.compileErrors(generation.files());
        assertTrue(errors.isEmpty(), "generated code does not compile: " + errors);
    }

    @Test
    void generatesInterfaceStructsAndEnumsThatCompile() throws Exception {
        var generation = GeneratedCode.generate(DEMO, true);
        assertEquals(List.of("Point.java", "Rect.java", "Color.java", "TestApi.java"),
                List.copyOf(generation.files().keySet()));
        assertCompiles(generation);
    }

    @Test
    void interfaceUsesCTypeOnlyWhereTheRuntimeCannotInferIt() {
        String api = file(GeneratedCode.generate(DEMO, true), "TestApi.java");
        assertTrue(api.contains("    int add(int a, int b);"), api);
        assertTrue(api.contains("@NativeName(\"get_last_error\")\n    @CType(\"unsigned long\")\n    int getLastError();"), api);
        assertTrue(api.contains("MemorySegment openDevice(String name);"), api);
        assertTrue(api.contains("Point makePoint(int x, int y);"), api);
        assertTrue(api.contains("void setRect(@CType(\"Rect*\") Rect rect);"), api);
        assertFalse(api.contains("@CType(\"int\")"), api);
    }

    @Test
    void structsInlineNestedStructsAndImportOnlyWhatTheyUse() {
        var generation = GeneratedCode.generate(DEMO, true);
        String rect = file(generation, "Rect.java");
        assertTrue(rect.contains("@MiteInline\n    public Point min;"), rect);
        assertTrue(rect.contains("public int flags;"), rect);
        String point = file(generation, "Point.java");
        assertFalse(point.contains("MiteInline"), point);
        assertFalse(point.contains("MemorySegment"), point);
    }

    @Test
    void enumConstantsKeepTheirCNames() {
        String color = file(GeneratedCode.generate(DEMO, true), "Color.java");
        assertTrue(color.contains("public static final int RED = 0;"), color);
        assertTrue(color.contains("public static final int GREEN = 5;"), color);
        String modes = file(GeneratedCode.generate("enum Mode { MODE_READ = 0x1, MODE_ALL = 0x10, MODE_NEXT };", true), "Mode.java");
        assertTrue(modes.contains("MODE_NEXT = 17;"), modes);
    }

    @Test
    void longFollowsTheTargetAbi() {
        String header = "unsigned long f(long x);";
        String windows = file(GeneratedCode.generate(header, true), "TestApi.java");
        String posix = file(GeneratedCode.generate(header, false), "TestApi.java");
        assertTrue(windows.contains("@CType(\"unsigned long\")\n    int f(@CType(\"long\") int x);"), windows);
        assertTrue(posix.contains("@CType(\"unsigned long\")\n    long f(@CType(\"long\") long x);"), posix);
    }

    @Test
    void charPointersFollowConstness() throws Exception {
        var generation = GeneratedCode.generate(
                "int a(const char* in);\nint b(char* buf, unsigned n);\nconst char* c(void);\nint d(char** argv);\nint e(unsigned char* raw);", false);
        String api = file(generation, "TestApi.java");
        assertTrue(api.contains("int a(String in);"), api);
        assertTrue(api.contains("int b(@CType(\"char*\") byte[] buf, @CType(\"unsigned int\") int n);"), api);
        assertTrue(api.contains("String c();"), api);
        assertTrue(api.contains("int d(MemorySegment argv);"), api);
        assertTrue(api.contains("int e(MemorySegment raw);"), api);
        assertCompiles(generation);
    }

    @Test
    void unnamedParametersGetDistinctNames() throws Exception {
        var generation = GeneratedCode.generate("int add(int, int);\nvoid f(const char*);", false);
        assertTrue(file(generation, "TestApi.java").contains("int add(int arg1, int arg2);"));
        assertCompiles(generation);
    }

    @Test
    void arrayParametersBecomePointers() throws Exception {
        var generation = GeneratedCode.generate("int sum(int xs[], int n);", false);
        assertTrue(file(generation, "TestApi.java").contains("int sum(MemorySegment xs, int n);"));
        assertCompiles(generation);
    }

    @Test
    void structsThatCannotBeGeneratedAreNeverReferenced() throws Exception {
        var generation = GeneratedCode.generate("""
                typedef struct Bad { int x : 3; } Bad;
                typedef struct Holder { Bad inner; Bad* ptr; int ok; } Holder;
                typedef struct Fine { int a; Bad* link; } Fine;
                void use_bad(Bad* b);
                void by_value(Bad b);
                """, false);
        assertFalse(generation.files().containsKey("Bad.java"));
        assertFalse(generation.files().containsKey("Holder.java"));
        String fine = file(generation, "Fine.java");
        assertTrue(fine.contains("public MemorySegment link;"), fine);
        String api = file(generation, "TestApi.java");
        assertTrue(api.contains("void useBad(MemorySegment b);"), api);
        assertFalse(api.contains("byValue"), api);
        assertTrue(generation.warnings().stream().anyMatch(w -> w.contains("struct Holder skipped")));
        assertCompiles(generation);
    }

    @Test
    void functionsTakingOrReturningStructsByValueAreSkipped() {
        var generation = GeneratedCode.generate("typedef struct P { int x; } P;\nP make(void);\nvoid take(P p);", false);
        String api = file(generation, "TestApi.java");
        assertFalse(api.contains("make"), api);
        assertFalse(api.contains("take"), api);
        assertEquals(2, generation.warnings().stream().filter(w -> w.contains("skipped")).count());
    }

    @Test
    void typesNamedLikeTheInterfaceOrJavaClassesDoNotBreakTheOutput() throws Exception {
        var generation = GeneratedCode.generate("""
                struct TestApi { int a; };
                struct String { char* s; };
                struct Point { int x; };
                struct point { int y; };
                int f(struct String* s);
                """, false);
        assertTrue(generation.warnings().stream().anyMatch(w -> w.contains("struct TestApi skipped")));
        assertTrue(generation.warnings().stream().anyMatch(w -> w.contains("struct point skipped")));
        assertTrue(generation.files().containsKey("String_.java"));
        assertCompiles(generation);
    }

    @Test
    void javaKeywordsAndObjectMethodsAreEscaped() throws Exception {
        var generation = GeneratedCode.generate("void class(int new, int int_);\nint getClass(void);\nint hashCode(int v);", false);
        String api = file(generation, "TestApi.java");
        assertTrue(api.contains("@NativeName(\"class\")\n    void class_(int new_, int int_);"), api);
        assertTrue(api.contains("@NativeName(\"getClass\")\n    int getClass_();"), api);
        assertCompiles(generation);
    }

    @Test
    void duplicateAndClashingFunctionsAreReported() throws Exception {
        var generation = GeneratedCode.generate("""
                int dup(int a);
                int dup(int a);
                int other(int a);
                int other(long a);
                int a_b(int x);
                int aB(int x);
                """, false);
        String api = file(generation, "TestApi.java");
        assertEquals(1, api.split("int dup\\(", -1).length - 1);
        assertTrue(generation.warnings().stream().anyMatch(w -> w.contains("other declared twice")));
        assertTrue(generation.warnings().stream().anyMatch(w -> w.contains("aB skipped")));
        assertFalse(generation.warnings().stream().anyMatch(w -> w.contains("dup")));
        assertCompiles(generation);
    }

    @Test
    void fixedArraysAndRareIntegerSpellings() throws Exception {
        var generation = GeneratedCode.generate("""
                struct Packet { unsigned char id[4]; float v[3]; char* label; };
                signed short a(unsigned short int b);
                unsigned long long int c(signed long d);
                wchar_t e(void);
                """, false);
        String packet = file(generation, "Packet.java");
        assertTrue(packet.contains("@MiteInline(length = 4)\n    public byte[] id;"), packet);
        assertTrue(packet.contains("public String label;"), packet);
        assertTrue(generation.warnings().stream().noneMatch(w -> w.contains("skipped")), generation.warnings().toString());
        assertCompiles(generation);
    }

    @Test
    void wideEnumValuesAreEmittedAsIntBitPatterns() throws Exception {
        var generation = GeneratedCode.generate("enum Big { HI = 0x80000000, TOO_BIG = 0x100000000 };\nenum Ok { HI2 = 0x80000000 };", false);
        assertFalse(generation.files().containsKey("Big.java"));
        assertTrue(file(generation, "Ok.java").contains("HI2 = (int) 0x80000000L;"));
        assertCompiles(generation);
    }

    @Test
    void realisticHeaderEndToEndCompiles() throws Exception {
        var generation = GeneratedCode.generate("""
                #ifndef LIB_H
                #define LIB_H
                #ifdef __cplusplus
                extern "C" {
                #endif
                #define LIB_API __attribute__((visibility("default")))
                typedef int32_t lib_status;
                typedef struct lib_ctx lib_ctx;
                typedef struct lib_config { uint32_t flags; double scale; char name[16]; lib_ctx* parent; } lib_config;
                typedef enum lib_mode { LIB_MODE_FAST = 1, LIB_MODE_SAFE = 2, LIB_MODE_ALL = 3 } lib_mode;
                typedef void (*lib_log_fn)(int level, const char* msg);
                LIB_API lib_ctx* lib_open(const lib_config* config);
                LIB_API lib_status lib_run(lib_ctx* ctx, lib_mode mode, const uint8_t* data, size_t len);
                LIB_API void lib_set_logger(lib_log_fn fn);
                LIB_API void lib_close(lib_ctx*);
                #ifdef __cplusplus
                }
                #endif
                #endif
                """, false);
        assertTrue(generation.files().containsKey("LibConfig.java"));
        assertTrue(generation.files().containsKey("LibMode.java"));
        String api = file(generation, "TestApi.java");
        assertTrue(api.contains("MemorySegment libOpen(@CType(\"LibConfig*\") LibConfig config);"), api);
        assertTrue(api.contains("void libSetLogger(MemorySegment fn);"), api);
        assertTrue(api.contains("void libClose(MemorySegment arg1);"), api);
        assertCompiles(generation);
    }
}
