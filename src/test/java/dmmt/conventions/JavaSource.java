package dmmt.conventions;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A light lexical view of one Java source file for the convention checks: its comments, and its methods with their line
 * spans. It is a brace scan, not a parser: comments, string, text-block and char literals are blanked first, then each
 * {@code {} directly inside a type body is classified by the declaration text before it.
 * <p>
 * A method spans from the line of its name to the line of its closing brace. Constructors and record compact
 * constructors count as methods; initializer blocks, enum constant bodies and lambdas do not. Methods of local and
 * anonymous classes are part of the enclosing method.
 */
final class JavaSource {
    /** One comment: the line it starts on and its text including the delimiters. */
    record Comment(int line, String text) {
    }

    /** One method: {@code Type.name}, with {@code ~2}, {@code ~3} ... for later overloads, and its length in lines. */
    record Method(String name, int lines) {
    }

    private static final Pattern ANNOTATION = Pattern.compile("@(?!interface\\b)[\\w.]+(\\s*\\([^()]*\\))?");
    private static final Pattern TYPE = Pattern.compile("\\b(class|interface|enum|record)\\s+(\\w+)");
    private static final Pattern METHOD_END = Pattern.compile("\\)\\s*(throws\\s+[\\w.<>?,\\s\\[\\]]+)?$");
    private static final Pattern NAME_BEFORE = Pattern.compile("(\\w+)\\s*$");

    private final String text;
    private final String code;
    private final int[] lineStarts;
    private final List<Comment> comments = new ArrayList<>();
    private final List<Method> methods = new ArrayList<>();

    JavaSource(String text) {
        this.text = text;
        this.lineStarts = lineStarts(text);
        this.code = blank();
        findMethods();
    }

    List<Comment> comments() {
        return comments;
    }

    List<Method> methods() {
        return methods;
    }

    /** The physical line count, as an editor shows it. */
    int lines() {
        return text.isEmpty() ? 0 : lineStarts.length - (text.endsWith("\n") ? 1 : 0);
    }

    private static int[] lineStarts(String text) {
        List<Integer> starts = new ArrayList<>(List.of(0));
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') starts.add(i + 1);
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    private int lineOf(int offset) {
        int low = 0, high = lineStarts.length - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (lineStarts[mid] <= offset) low = mid; else high = mid - 1;
        }
        return low + 1;
    }

    /** The text with comments and literal contents replaced by spaces (line breaks kept); records the comments. */
    private String blank() {
        StringBuilder out = new StringBuilder(text);
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            int end;
            if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                end = text.indexOf('\n', i);
                if (end < 0) end = n;
                comments.add(new Comment(lineOf(i), text.substring(i, end)));
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                end = text.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                comments.add(new Comment(lineOf(i), text.substring(i, end)));
            } else if (text.startsWith("\"\"\"", i)) {
                end = literalEnd(i + 3, "\"\"\"");
            } else if (c == '"' || c == '\'') {
                end = literalEnd(i + 1, String.valueOf(c));
            } else {
                i++;
                continue;
            }
            for (int k = i; k < end; k++) if (out.charAt(k) != '\n') out.setCharAt(k, ' ');
            i = end;
        }
        return out.toString();
    }

    private int literalEnd(int from, String close) {
        int i = from;
        while (i < text.length()) {
            if (text.charAt(i) == '\\') i += 2;
            else if (text.startsWith(close, i)) return i + close.length();
            else if (close.length() == 1 && text.charAt(i) == '\n') return i;
            else i++;
        }
        return text.length();
    }

    private enum Kind { TYPE, METHOD, OTHER }

    private record Block(Kind kind, String name, boolean isEnum, boolean isRecord, int nameOffset) {
    }

    private void findMethods() {
        Deque<Block> stack = new ArrayDeque<>();
        Map<String, Integer> seen = new HashMap<>();
        Map<Block, Boolean> enumConstantsDone = new IdentityHashMap<>();
        int headerStart = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == ';') {
                if (!stack.isEmpty() && stack.peek().isEnum) enumConstantsDone.put(stack.peek(), true);
                headerStart = i + 1;
            } else if (c == '{') {
                Block parent = stack.peek();
                if (parent == null || parent.kind == Kind.TYPE) {
                    boolean inConstants = parent != null && parent.isEnum && !enumConstantsDone.containsKey(parent);
                    stack.push(classify(code.substring(headerStart, i), headerStart, parent, inConstants));
                } else {
                    stack.push(new Block(Kind.OTHER, null, false, false, -1));
                }
                headerStart = i + 1;
            } else if (c == '}') {
                Block block = stack.pop();
                if (block.kind == Kind.METHOD) {
                    String owner = typePath(stack);
                    String name = owner.isEmpty() ? block.name : owner + "." + block.name;
                    int count = seen.merge(name, 1, Integer::sum);
                    methods.add(new Method(count == 1 ? name : name + "~" + count, lineOf(i) - lineOf(block.nameOffset) + 1));
                }
                headerStart = i + 1;
            }
        }
    }

    private static String typePath(Deque<Block> stack) {
        List<String> names = new ArrayList<>();
        stack.descendingIterator().forEachRemaining(block -> {
            if (block.kind == Kind.TYPE) names.add(block.name);
        });
        return String.join(".", names);
    }

    private Block classify(String rawHeader, int headerOffset, Block parent, boolean inEnumConstants) {
        String header = blankAnnotations(rawHeader);
        String trimmed = header.strip();
        Block other = new Block(Kind.OTHER, null, false, false, -1);
        if (inEnumConstants || trimmed.contains("=") || trimmed.contains("->") || trimmed.matches("(?s).*\\bnew\\b.*")) {
            return other;
        }
        Matcher type = TYPE.matcher(trimmed);
        if (type.find()) {
            String keyword = type.group(1);
            return new Block(Kind.TYPE, type.group(2), keyword.equals("enum"), keyword.equals("record"), -1);
        }
        if (parent != null && parent.isRecord && trimmed.matches("(?s)(\\w+\\s+)*" + Pattern.quote(parent.name))) {
            return new Block(Kind.METHOD, parent.name, false, false, headerOffset + header.lastIndexOf(parent.name));
        }
        Matcher end = METHOD_END.matcher(header);
        if (!end.find()) return other;
        int open = matchingOpen(header, end.start());
        if (open < 0) return other;
        Matcher name = NAME_BEFORE.matcher(header.substring(0, open));
        if (!name.find()) return other;
        return new Block(Kind.METHOD, name.group(1), false, false, headerOffset + name.start(1));
    }

    /** The header with annotations (and their arguments) blanked, offsets kept. */
    private static String blankAnnotations(String header) {
        Matcher matcher = ANNOTATION.matcher(header);
        StringBuilder out = new StringBuilder(header);
        while (matcher.find()) for (int k = matcher.start(); k < matcher.end(); k++) if (out.charAt(k) != '\n') out.setCharAt(k, ' ');
        return out.toString();
    }

    private static int matchingOpen(String header, int close) {
        int depth = 0;
        for (int i = close; i >= 0; i--) {
            char c = header.charAt(i);
            if (c == ')') depth++;
            else if (c == '(' && --depth == 0) return i;
        }
        return -1;
    }
}
