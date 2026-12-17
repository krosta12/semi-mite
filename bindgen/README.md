# semi-mite bindgen

A small, build-time generator that reads a C header and writes annotation-based
Java sources for `Mite.use(...)`.

It is **experimental and frozen**: it is a helper for simple C APIs, not a
replacement for a C compiler and not a path to 95% of C++ libraries.

- separate Gradle module; not part of the runtime jar;
- no external parser (`clang`/`libclang` are not used and not required);
- only the JDK is needed to run it;
- anything unsupported is skipped and reported as a warning; the generator does
  not guess.

## Supported subset

- `typedef` of primitives, pointers, structs and enums;
- `struct` fields: primitives, pointers, nested structs, fixed arrays;
- `enum` constants: decimal/hex/octal/binary literals, earlier constants,
  automatic `+1`;
- function prototypes with supported primitive/pointer/string parameters;
- common decoration: `extern "C"`, `__declspec`, `__attribute__`, `WINAPI`,
  `*_API`/`*_EXPORT` macros, comments and preprocessor lines (ignored with one
  warning).

Generated Java:

| C | Java |
|---|---|
| `int`, `DWORD`, `BOOL`, `HRESULT` | `int` |
| `long` (Windows target) | `int` |
| `long` (POSIX target) | `long` |
| `long long`, `int64_t` | `long` |
| `size_t` (64-bit) | `long` |
| `float`, `double` | `float`, `double` |
| `char`, `unsigned char` | `byte` |
| `const char*` / `char*` return | `String` |
| mutable `char*` parameter | `byte[]` |
| `T*` | `MemorySegment` or generated `@MiteStruct` class |
| struct by value in a field | `@MiteInline` |

Enums become an `int` parameter plus a Java class with `public static final int`
constants.

## Not supported

- preprocessor evaluation, `#include`, `#define` substitution;
- unions, bit-fields, anonymous/nested aggregate definitions;
- function pointers as typed callbacks (they are exposed as `MemorySegment`);
- variadic functions;
- structs by value as function parameters or returns;
- C++ namespaces, classes, templates, exceptions;
- enum expressions other than a literal or an earlier constant (`1 << 4` is
  skipped with a warning).

Unsupported declarations are skipped; a generated file never references a
struct class that was not generated.

## Running

```bash
./gradlew :bindgen:run --args="--header native/demo.h --output build/generated --package com.example.api --interface DemoApi --target windows"
```

Paths are resolved against the repository root. Files are written to
`<output>/<package path>/` and existing files are overwritten (old generated
files are not deleted).

| Option | Required | Description |
|---|---|---|
| `--header <path>` | yes | C header to read |
| `--output <dir>` | yes | output root; package directories are created |
| `--package <name>` | no | Java package, default `generated` |
| `--interface <Name>` | no | interface name, default `<HeaderName>Api` |
| `--target <abi>` | no | `windows` or `posix`; default = host OS |
| `--help`, `-h` | no | usage |

Exit codes: `0` success (warnings do not fail), `1` I/O error, `2` usage error.

## Status

Frozen at the subset above. Do not add new C constructs without removing
something else: the project is deliberately ending feature work here.

Known limits that stay open are listed under "Not supported". The runtime itself
is independent of this module; deleting `bindgen/` and the `include 'bindgen'`
line in `settings.gradle` leaves `semi-mite` fully functional.

Tests: `./gradlew :bindgen:test`.
