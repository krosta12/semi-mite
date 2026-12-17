package io.github.krosta12.semimite.bindgen;

import io.github.krosta12.semimite.bindgen.CHeader.CFunction;
import io.github.krosta12.semimite.bindgen.CHeader.CStruct;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimpleCHeaderParserTest {

    private static SimpleCHeaderParser.Result parse(String source) {
        return new SimpleCHeaderParser().parse(source);
    }

    private static CFunction function(SimpleCHeaderParser.Result result, String name) {
        return result.header().functions().stream().filter(f -> f.name().equals(name)).findFirst().orElse(null);
    }

    @Test
    void parsesTypedefsStructsEnumsAndFunctions() {
        var result = parse("""
                #ifndef DEMO_H
                #define DEMO_H
                typedef unsigned long DWORD;
                typedef struct Point { int x; int y; } Point;
                typedef enum Color { RED, GREEN = 5, BLUE } Color;
                int add(int a, int b);
                #endif
                """);
        CHeader header = result.header();
        assertEquals("unsigned long", header.typedefs().get("DWORD"));
        assertEquals("struct Point", header.typedefs().get("Point"));
        assertEquals(2, header.structs().get("Point").fields().size());
        assertTrue(header.structs().get("Point").complete());
        assertEquals(java.util.Map.of("RED", 0L, "GREEN", 5L, "BLUE", 6L), header.enums().get("Color").constants());
        assertEquals("int", function(result, "add").returnType());
    }

    @Test
    void preprocessorDirectivesAreSummarisedInOneWarning() {
        var result = parse("#include <a.h>\n#define X 1\n#if 0\n#endif\nint f(void);\n");
        assertEquals(1, result.warnings().stream().filter(w -> w.contains("preprocessor")).count());
        assertTrue(result.warnings().get(0).startsWith("4 preprocessor"));
    }

    @Test
    void backslashContinuedMacroDoesNotSwallowNextDeclaration() {
        var result = parse("#define SUM(a, b) \\\n    ((a) + (b))\nint after(void);\n");
        assertNotNull(function(result, "after"));
    }

    @Test
    void enumValuesFollowSimpleLiteralsAndReferences() {
        var result = parse("enum E { A = 0x10, B, C = A, D = 020, F = 0b101, G };");
        assertEquals(java.util.Map.of("A", 16L, "B", 17L, "C", 16L, "D", 16L, "F", 5L, "G", 6L),
                result.header().enums().get("E").constants());
    }

    @Test
    void enumExpressionsAreSkippedInsteadOfGuessed() {
        var result = parse("enum E { A = 1 << 4, B };");
        assertFalse(result.header().enums().containsKey("E"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("expected an integer literal")));
    }

    @Test
    void enumWithUnevaluableConstantIsSkippedWithWarning() {
        var result = parse("enum E { A = SOME_MACRO, B };");
        assertFalse(result.header().enums().containsKey("E"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("enum E skipped")));
    }

    @Test
    void laterEnumMayReferenceEarlierConstants() {
        var result = parse("enum A { X = 4 }; enum B { Y = X };");
        assertEquals(4L, result.header().enums().get("B").constants().get("Y"));
    }

    @Test
    void pointerAttachedToTheNameIsStillAFunction() {
        var result = parse("char *get_name(int id);\nint *get_ints(void);\nconst char * const k(void);");
        assertEquals("char*", function(result, "get_name").returnType());
        assertEquals("int*", function(result, "get_ints").returnType());
        assertEquals("const char*", function(result, "k").returnType());
    }

    @Test
    void unnamedParametersKeepTheirTypes() {
        var result = parse("int add(int, int);\nvoid f(const char*);\nvoid g(unsigned int, Point*);");
        assertEquals(List.of("int", "int"), function(result, "add").params().stream().map(CHeader.CParam::type).toList());
        assertEquals("const char*", function(result, "f").params().get(0).type());
        assertEquals("", function(result, "f").params().get(0).name());
        assertEquals("unsigned int", function(result, "g").params().get(0).type());
        assertEquals("Point*", function(result, "g").params().get(1).type());
    }

    @Test
    void arrayParametersDecayToPointers() {
        var result = parse("int sum(int xs[], int n);\nvoid m(char names[4]);");
        assertEquals("int*", function(result, "sum").params().get(0).type());
        assertEquals("char*", function(result, "m").params().get(0).type());
    }

    @Test
    void charPointerPointerIsNotCollapsedToCharPointer() {
        assertEquals("char**", function(parse("int run(int argc, char** argv);"), "run").params().get(1).type());
    }

    @Test
    void namedAndNamelessDeclaratorsShareOnlyTheBaseType() {
        var result = parse("struct Pair { int* a, b; char c[8]; };");
        var fields = result.header().structs().get("Pair").fields();
        assertEquals("int*", fields.get(0).cType());
        assertEquals("int", fields.get(1).cType());
        assertEquals(8, fields.get(2).arrayLength());
    }

    @Test
    void functionPointersAreRawPointers() {
        var result = parse("""
                typedef int (*Callback)(int, void*);
                struct Ops { Callback cb; int (*direct)(int); int n; };
                void set_cb(Callback cb, void (*other)(void));
                """);
        assertEquals("void*", result.header().typedefs().get("Callback"));
        assertEquals("void*", result.header().structs().get("Ops").fields().get(1).cType());
        assertEquals("void*", function(result, "set_cb").params().get(1).type());
        assertTrue(result.header().structs().get("Ops").complete());
    }

    @Test
    void bitFieldsAndNestedAggregatesMarkTheStructIncomplete() {
        var result = parse("struct A { int x : 3; int y; };\nstruct B { union { int i; float f; } u; };");
        CStruct a = result.header().structs().get("A");
        CStruct b = result.header().structs().get("B");
        assertFalse(a.complete());
        assertFalse(b.complete());
    }

    @Test
    void arrayTypedefIsReportedNotMisparsed() {
        var result = parse("typedef char name_t[10];");
        assertFalse(result.header().typedefs().containsKey("name_t"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("array typedef")));
    }

    @Test
    void exportMacrosAndAttributesAreStripped() {
        var result = parse("""
                __declspec(dllexport) int __stdcall a(int x);
                MYLIB_API int b(void);
                int c(const char* fmt) __attribute__((format(printf, 1, 2)));
                """);
        assertNotNull(function(result, "a"));
        assertNotNull(function(result, "b"));
        assertNotNull(function(result, "c"));
    }

    @Test
    void functionBodiesAreSkippedWithoutSwallowingTheNextDeclaration() {
        var result = parse("static inline int twice(int x) { return x * 2; }\nint next(void);");
        assertNotNull(function(result, "next"));
        assertEquals(null, function(result, "twice"));
    }

    @Test
    void typedefPointerAndMultipleAliases() {
        var result = parse("typedef struct Node { int v; } Node, *NodePtr;\ntypedef int a_t, *b_t;");
        assertEquals("struct Node*", result.header().typedefs().get("NodePtr"));
        assertEquals("int*", result.header().typedefs().get("b_t"));
    }

    @Test
    void externCBlocksAndForwardDeclarationsAreTransparent() {
        var result = parse("""
                #ifdef __cplusplus
                extern "C" {
                #endif
                struct Opaque;
                int f(struct Opaque* o);
                #ifdef __cplusplus
                }
                #endif
                """);
        assertNotNull(function(result, "f"));
        assertTrue(result.warnings().stream().noneMatch(w -> w.contains("Opaque") && w.contains("ignored declaration")));
    }

    @Test
    void variadicFunctionsAreSkipped() {
        var result = parse("int printf_like(const char* fmt, ...);");
        assertEquals(null, function(result, "printf_like"));
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("variadic")));
    }
}
