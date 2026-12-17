package io.github.krosta12.semimite.bindgen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Small C header parser. Reads typedefs, structs, enums and function prototypes.
 * It is not a full C parser and has no preprocessor. Anything it does not
 * understand is skipped with a warning.
 */
public final class SimpleCHeaderParser {

    public record Result(CHeader header, List<String> warnings) {
    }

    private static final Set<String> BUILTIN_WORDS = Set.of(
            "void", "char", "short", "int", "long", "float", "double", "signed", "unsigned",
            "_Bool", "bool", "wchar_t");
    private static final Set<String> IGNORED_SPECIFIERS = Set.of(
            "extern", "static", "inline", "__inline", "__inline__", "__forceinline", "register",
            "volatile", "restrict", "__restrict", "__restrict__", "_Noreturn");
    private static final Set<String> AGGREGATES = Set.of("struct", "enum", "union");

    private static final Pattern TOKEN = Pattern.compile("\\.\\.\\.|[A-Za-z_]\\w*|\\d\\w*|[*\\[\\](){},:=]|\\S");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern LINE_COMMENT = Pattern.compile("//[^\\n]*");
    private static final Pattern CALLING_CONVENTION = Pattern.compile(
            "\\b(?:__cdecl|_cdecl|__stdcall|_stdcall|__fastcall|__vectorcall|WINAPI|APIENTRY|CALLBACK|EXPORT)\\b");
    /** Export macros like {@code MYLIB_API}. */
    private static final Pattern EXPORT_MACRO = Pattern.compile("\\b[A-Z][A-Z0-9_]*_(?:API|EXPORT|EXPORTS|DECL|CALL)\\b");
    private static final Pattern DECORATOR = Pattern.compile("\\b(?:__declspec|__attribute__|__attribute|__asm__|__asm)\\s*\\(");
    private static final Pattern EXTERN_C = Pattern.compile("extern\\s+\"C(?:\\+\\+)?\"\\s*\\{?");
    private static final Pattern NUMERIC_LENGTH = Pattern.compile("(\\d+)[uUlL]*");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_]\\w*");

    public Result parse(Path header) throws IOException {
        return parse(Files.readString(header));
    }

    public Result parse(String source) {
        return new Run().execute(source);
    }

    // ------------------------------------------------------------------ declarator model

    /** A parsed declaration, e.g. {@code const char *name[4]}. */
    private record Decl(String base, int stars, String name, List<String> dims, boolean funcPtr) {
        /** C type text. Function pointers are plain pointers. */
        String type() {
            return funcPtr ? "void*" : base + "*".repeat(stars);
        }
    }

    private record Declarator(int stars, String name, List<String> dims, boolean funcPtr) {
    }

    // ------------------------------------------------------------------ parsing state

    private static final class Run {
        final List<String> warnings = new ArrayList<>();
        final Map<String, CHeader.CStruct> structs = new LinkedHashMap<>();
        final Map<String, CHeader.CEnum> enums = new LinkedHashMap<>();
        final Map<String, String> typedefs = new LinkedHashMap<>();
        final List<CHeader.CFunction> functions = new ArrayList<>();
        /** Enum constants are global in C, so later enums can use earlier ones. */
        final Map<String, Long> enumConstants = new LinkedHashMap<>();

        Result execute(String source) {
            String cleaned = clean(source);
            for (String raw : splitDeclarations(cleaned)) {
                String declaration = raw.trim();
                if (declaration.endsWith(";")) {
                    declaration = declaration.substring(0, declaration.length() - 1).trim();
                }
                if (!declaration.isEmpty()) {
                    handle(declaration);
                }
            }
            return new Result(new CHeader(structs, enums, typedefs, functions), warnings);
        }

        // -------------------------------------------------------------- cleaning

        private String clean(String source) {
            String text = source.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n');
            text = text.replace("\\\n", " ");
            text = BLOCK_COMMENT.matcher(text).replaceAll(" ");
            text = LINE_COMMENT.matcher(text).replaceAll(" ");

            StringBuilder code = new StringBuilder();
            int directives = 0;
            for (String line : text.split("\n", -1)) {
                if (line.trim().startsWith("#")) {
                    directives++;
                } else {
                    code.append(line).append('\n');
                }
            }
            if (directives > 0) {
                warnings.add(directives + " preprocessor directive(s) ignored: macros are not expanded "
                        + "and every #if/#else branch is parsed");
            }

            text = code.toString();
            text = EXTERN_C.matcher(text).replaceAll(" ");
            text = removeCalls(text);
            text = CALLING_CONVENTION.matcher(text).replaceAll(" ");
            text = EXPORT_MACRO.matcher(text).replaceAll(" ");
            return text.replaceAll("\\s+", " ").trim();
        }

        /** Removes {@code __attribute__((...))}. */
        private static String removeCalls(String text) {
            Matcher matcher = DECORATOR.matcher(text);
            StringBuilder result = new StringBuilder();
            int last = 0;
            while (matcher.find(last)) {
                int open = matcher.end() - 1;
                int close = matching(text, open);
                if (close < 0) break;
                result.append(text, last, matcher.start()).append(' ');
                last = close + 1;
            }
            return result.append(text, last, text.length()).toString();
        }

        private List<String> splitDeclarations(String text) {
            List<String> result = new ArrayList<>();
            StringBuilder current = new StringBuilder();
            int depth = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '{') depth++;
                if (c == '}') {
                    if (depth == 0) continue; // stray brace left over from an extern "C" block
                    depth--;
                }
                current.append(c);
                if (c == '}' && depth == 0 && isFunctionBody(current)) {
                    warnings.add("function definition ignored: " + abbreviate(current.toString()));
                    current.setLength(0);
                } else if (c == ';' && depth == 0) {
                    result.add(current.toString());
                    current.setLength(0);
                }
            }
            if (!current.toString().isBlank()) {
                result.add(current.toString());
            }
            return result;
        }

        /** True for {@code int f(void) { ... }}. */
        private static boolean isFunctionBody(CharSequence declaration) {
            String text = declaration.toString();
            int brace = text.indexOf('{');
            return brace > 0 && text.substring(0, brace).trim().endsWith(")");
        }

        // -------------------------------------------------------------- dispatch

        private void handle(String declaration) {
            if (declaration.startsWith("typedef ")) {
                parseTypedef(declaration.substring("typedef ".length()).trim());
                return;
            }
            if (isForwardDeclaration(declaration)) {
                return; // "struct Foo;" has no members, nothing to generate
            }
            String first = firstWord(declaration);
            if (AGGREGATES.contains(first) && declaration.indexOf('{') >= 0
                    && !(declaration.indexOf('(') >= 0 && declaration.indexOf('(') < declaration.indexOf('{'))) {
                parseAggregate(declaration, List.of());
            } else if (declaration.contains("(")) {
                parseFunction(declaration);
            } else {
                warnings.add("ignored declaration: " + abbreviate(declaration));
            }
        }

        /** True for {@code struct Foo;}, {@code enum Bar;} and {@code union Baz;}. */
        private static boolean isForwardDeclaration(String declaration) {
            return AGGREGATES.contains(firstWord(declaration))
                    && declaration.indexOf('{') < 0
                    && !declaration.contains("(")
                    && tokens(declaration).size() == 2;
        }

        // -------------------------------------------------------------- typedefs

        private void parseTypedef(String declaration) {
            int brace = declaration.indexOf('{');
            if (brace >= 0 && !(declaration.indexOf('(') >= 0 && declaration.indexOf('(') < brace)) {
                int end = declaration.lastIndexOf('}');
                if (end < brace) {
                    warnings.add("unrecognised typedef: " + abbreviate(declaration));
                    return;
                }
                List<Declarator> aliases = new ArrayList<>();
                for (String part : splitTop(declaration.substring(end + 1), ',')) {
                    Declarator alias = parseDeclarator(tokens(part), 0);
                    if (alias == null || alias.name().isEmpty()) {
                        warnings.add("unrecognised typedef declarator: " + abbreviate(part));
                        return;
                    }
                    aliases.add(alias);
                }
                parseAggregate(declaration.substring(0, end + 1), aliases);
                return;
            }

            List<String> parts = splitTop(declaration, ',');
            Decl first = parts.isEmpty() ? null : parseDecl(parts.get(0));
            if (first == null || first.name().isEmpty()) {
                warnings.add("unrecognised typedef: " + abbreviate(declaration));
                return;
            }
            addTypedef(first);
            for (int i = 1; i < parts.size(); i++) {
                Decl extra = parseDeclaratorOnly(parts.get(i), first.base());
                if (extra == null || extra.name().isEmpty()) {
                    warnings.add("unrecognised typedef declarator: " + abbreviate(parts.get(i)));
                    continue;
                }
                addTypedef(extra);
            }
        }

        private void addTypedef(Decl decl) {
            if (!decl.dims().isEmpty()) {
                warnings.add("array typedef ignored: " + decl.name());
                return;
            }
            typedefs.put(decl.name(), decl.type());
        }

        // -------------------------------------------------------------- aggregates

        /** @param aliases typedef declarators following the closing brace, if any */
        private void parseAggregate(String declaration, List<Declarator> aliases) {
            int brace = declaration.indexOf('{');
            int end = declaration.lastIndexOf('}');
            if (brace < 0 || end < brace) {
                warnings.add("unrecognised aggregate: " + abbreviate(declaration));
                return;
            }
            List<String> prefix = tokens(declaration.substring(0, brace));
            prefix.removeIf(IGNORED_SPECIFIERS::contains);
            String keyword = prefix.isEmpty() ? "" : prefix.get(0);
            if (!AGGREGATES.contains(keyword)) {
                warnings.add("unrecognised aggregate: " + abbreviate(declaration));
                return;
            }
            String name = prefix.size() > 1 ? prefix.get(1) : (aliases.isEmpty() ? "" : aliases.get(0).name());
            if (name.isEmpty()) {
                warnings.add("anonymous " + keyword + " ignored: " + abbreviate(declaration));
                return;
            }
            String body = declaration.substring(brace + 1, end);

            if (keyword.equals("union")) {
                warnings.add("union ignored: " + name);
                return;
            }
            for (Declarator alias : aliases) {
                typedefs.put(alias.name(), keyword + " " + name + "*".repeat(alias.stars()));
            }
            if (keyword.equals("enum")) {
                CHeader.CEnum parsed = parseEnum(name, body);
                if (parsed != null) enums.put(name, parsed);
            } else {
                structs.put(name, parseStruct(name, body));
            }
        }

        private CHeader.CStruct parseStruct(String name, String body) {
            List<CHeader.CField> fields = new ArrayList<>();
            boolean complete = true;
            for (String raw : splitTop(body, ';')) {
                String member = raw.trim();
                if (member.isEmpty()) continue;
                if (member.contains("{")) {
                    warnings.add("nested aggregate in " + name + ": " + abbreviate(member));
                    complete = false;
                    continue;
                }
                if (member.contains(":")) {
                    warnings.add("bit-field in " + name + ": " + abbreviate(member));
                    complete = false;
                    continue;
                }
                List<String> parts = splitTop(member, ',');
                Decl first = parseDecl(parts.get(0));
                if (first == null || first.name().isEmpty()) {
                    warnings.add("unrecognised field in " + name + ": " + abbreviate(member));
                    complete = false;
                    continue;
                }
                complete &= addField(name, first, fields);
                for (int i = 1; i < parts.size(); i++) {
                    Decl extra = parseDeclaratorOnly(parts.get(i), first.base());
                    if (extra == null || extra.name().isEmpty()) {
                        warnings.add("unrecognised declarator in " + name + ": " + abbreviate(parts.get(i)));
                        complete = false;
                        continue;
                    }
                    complete &= addField(name, extra, fields);
                }
            }
            return new CHeader.CStruct(name, fields, complete);
        }

        private boolean addField(String owner, Decl decl, List<CHeader.CField> fields) {
            int length = 0;
            if (!decl.dims().isEmpty()) {
                Matcher matcher = NUMERIC_LENGTH.matcher(decl.dims().get(0));
                if (decl.dims().size() != 1 || !matcher.matches() || Integer.parseInt(matcher.group(1)) == 0) {
                    warnings.add("array length of " + owner + "." + decl.name()
                            + " is not a single numeric literal: " + decl.dims());
                    return false;
                }
                length = Integer.parseInt(matcher.group(1));
            }
            fields.add(new CHeader.CField(decl.name(), decl.type(), length));
            return true;
        }

        private CHeader.CEnum parseEnum(String name, String body) {
            Map<String, Long> values = new LinkedHashMap<>();
            Map<String, Long> scope = new LinkedHashMap<>(enumConstants);
            long next = 0;
            for (String raw : splitTop(body, ',')) {
                String item = raw.trim();
                if (item.isEmpty()) continue;
                int eq = item.indexOf('=');
                String constant = (eq >= 0 ? item.substring(0, eq) : item).trim();
                if (!IDENTIFIER.matcher(constant).matches()) {
                    warnings.add("enum " + name + " skipped: unrecognised constant " + abbreviate(item));
                    return null;
                }
                long value = next;
                if (eq >= 0) {
                    String expression = item.substring(eq + 1).trim();
                    Long literal = enumLiteral(expression);
                    if (literal == null && IDENTIFIER.matcher(expression).matches()) {
                        literal = scope.get(expression);
                    }
                    if (literal == null) {
                        warnings.add("enum " + name + " skipped: expected an integer literal or earlier constant, got "
                                + constant + " = " + expression);
                        return null;
                    }
                    value = literal;
                }
                values.put(constant, value);
                scope.put(constant, value);
                next = value + 1;
            }
            enumConstants.putAll(values);
            return new CHeader.CEnum(name, values);
        }

        /** Parses a C integer literal (decimal, hex, octal, binary). Returns null if it is not one. */
        private static Long enumLiteral(String text) {
            String value = text.trim().replaceAll("[uUlL]+$", "");
            try {
                if (value.startsWith("0x") || value.startsWith("0X")) {
                    return Long.parseUnsignedLong(value.substring(2), 16);
                }
                if (value.startsWith("0b") || value.startsWith("0B")) {
                    return Long.parseUnsignedLong(value.substring(2), 2);
                }
                if (value.length() > 1 && value.startsWith("0")) {
                    return Long.parseLong(value, 8);
                }
                return Long.parseLong(value);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        // -------------------------------------------------------------- functions

        private void parseFunction(String declaration) {
            int open = declaration.indexOf('(');
            int close = matching(declaration, open);
            if (close < 0) {
                warnings.add("ignored function-like declaration: " + abbreviate(declaration));
                return;
            }
            Decl returned = parseDecl(declaration.substring(0, open));
            if (returned == null || returned.name().isEmpty() || returned.funcPtr() || !returned.dims().isEmpty()) {
                warnings.add("ignored function-like declaration: " + abbreviate(declaration));
                return;
            }
            String name = returned.name();
            String rawParams = declaration.substring(open + 1, close).trim();
            List<CHeader.CParam> params = new ArrayList<>();

            if (!rawParams.isEmpty() && !rawParams.equals("void")) {
                for (String raw : splitTop(rawParams, ',')) {
                    String text = raw.trim();
                    if (text.equals("...")) {
                        warnings.add("variadic function ignored: " + name);
                        return;
                    }
                    Decl param = parseDecl(text);
                    if (param == null || param.dims().size() > 1) {
                        warnings.add("unrecognised parameter in " + name + ": " + abbreviate(text));
                        return;
                    }
                    // An array parameter is a pointer in C.
                    String type = param.dims().isEmpty() ? param.type() : param.type() + "*";
                    params.add(new CHeader.CParam(type, param.name()));
                }
            }
            functions.add(new CHeader.CFunction(name, returned.type(), params));
        }
    }

    // ------------------------------------------------------------------ declarator parsing

    /**
     * Parses a declaration like {@code const char *name[4]} or {@code int (*cb)(int)}.
     * Returns null if the text is not understood.
     */
    private static Decl parseDecl(String text) {
        List<String> tokens = tokens(text);
        List<String> specifiers = new ArrayList<>();
        boolean isConst = false;
        int i = 0;
        while (i < tokens.size() && isWord(tokens.get(i))) {
            String token = tokens.get(i++);
            if (token.equals("const")) {
                isConst = true;
            } else if (IGNORED_SPECIFIERS.contains(token)) {
                continue;
            } else if (AGGREGATES.contains(token)) {
                if (i >= tokens.size() || !isWord(tokens.get(i))) return null;
                specifiers.add(token + " " + tokens.get(i++));
            } else {
                specifiers.add(token);
            }
        }
        Declarator declarator = parseDeclarator(tokens, i);
        if (declarator == null) return null;

        String name = declarator.name();
        if (name.isEmpty() && !declarator.funcPtr() && specifiers.size() >= 2) {
            // "Point p": the last word is the name, unless it is a type keyword.
            String last = specifiers.get(specifiers.size() - 1);
            if (!BUILTIN_WORDS.contains(last) && last.indexOf(' ') < 0) {
                name = last;
                specifiers.remove(specifiers.size() - 1);
            }
        }
        if (specifiers.isEmpty()) return null;
        String base = (isConst ? "const " : "") + String.join(" ", specifiers);
        return new Decl(base, declarator.stars(), name, declarator.dims(), declarator.funcPtr());
    }

    /** Parses the next declarator in {@code int a, *b;}. */
    private static Decl parseDeclaratorOnly(String text, String base) {
        Declarator declarator = parseDeclarator(tokens(text), 0);
        return declarator == null ? null
                : new Decl(base, declarator.stars(), declarator.name(), declarator.dims(), declarator.funcPtr());
    }

    private static Declarator parseDeclarator(List<String> tokens, int start) {
        int i = start;
        int stars = 0;
        while (i < tokens.size()) {
            String token = tokens.get(i);
            if (token.equals("*")) {
                stars++;
                i++;
            } else if (token.equals("const") || IGNORED_SPECIFIERS.contains(token)) {
                i++;
            } else {
                break;
            }
        }

        if (i < tokens.size() && tokens.get(i).equals("(")) {
            return parseFunctionPointer(tokens, i + 1);
        }

        String name = "";
        if (i < tokens.size() && isWord(tokens.get(i))) {
            name = tokens.get(i++);
        }
        List<String> dims = new ArrayList<>();
        while (i < tokens.size() && tokens.get(i).equals("[")) {
            StringBuilder dimension = new StringBuilder();
            int j = i + 1;
            while (j < tokens.size() && !tokens.get(j).equals("]")) {
                dimension.append(tokens.get(j++));
            }
            if (j >= tokens.size()) return null;
            dims.add(dimension.toString());
            i = j + 1;
        }
        return i == tokens.size() ? new Declarator(stars, name, dims, false) : null;
    }

    /** Parses {@code (*name)(params)}, after the opening parenthesis. */
    private static Declarator parseFunctionPointer(List<String> tokens, int start) {
        int i = start;
        int inner = 0;
        while (i < tokens.size() && tokens.get(i).equals("*")) {
            inner++;
            i++;
        }
        if (inner == 0) return null;
        String name = "";
        if (i < tokens.size() && isWord(tokens.get(i))) {
            name = tokens.get(i++);
        }
        if (i >= tokens.size() || !tokens.get(i++).equals(")")) return null;
        if (i >= tokens.size() || !tokens.get(i).equals("(")) return null;
        int depth = 0;
        for (; i < tokens.size(); i++) {
            if (tokens.get(i).equals("(")) depth++;
            if (tokens.get(i).equals(")") && --depth == 0) {
                i++;
                break;
            }
        }
        return depth == 0 && i == tokens.size() ? new Declarator(0, name, List.of(), true) : null;
    }

    // ------------------------------------------------------------------ small helpers

    private static List<String> tokens(String text) {
        List<String> result = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(text);
        while (matcher.find()) result.add(matcher.group());
        return result;
    }

    private static boolean isWord(String token) {
        char c = token.charAt(0);
        return Character.isLetter(c) || c == '_';
    }

    private static String firstWord(String text) {
        Matcher matcher = IDENTIFIER.matcher(text);
        return matcher.find() ? matcher.group() : "";
    }

    /** Returns the index of the matching closing parenthesis, or -1. */
    private static int matching(String text, int open) {
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            if (text.charAt(i) == '(') depth++;
            if (text.charAt(i) == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private static List<String> splitTop(String text, char separator) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            if (c == ')' || c == ']' || c == '}') depth--;
            if (c == separator && depth == 0) {
                result.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (!current.toString().isBlank()) result.add(current.toString());
        return result;
    }

    private static String abbreviate(String text) {
        String oneLine = text.replaceAll("\\s+", " ").trim();
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 77) + "...";
    }
}
