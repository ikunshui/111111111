package com.winlator.ai;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small dependency-free JSON parser/writer for the AI self-tests and strict model output checks.
 * Android's org.json is used elsewhere, but keeping the protocol layer pure-java makes the
 * diagnosis rules testable without an Android runtime.
 */
public final class AiJson {
    private AiJson() {}

    public static final class ParseException extends Exception {
        public ParseException(String message) {
            super(message);
        }
    }

    public static Object parse(String text) throws ParseException {
        Parser parser = new Parser(text == null ? "" : text);
        parser.skipWhitespace();
        Object value = parser.readValue(0);
        parser.skipWhitespace();
        if (parser.index != parser.text.length()) {
            throw new ParseException("trailing content at " + parser.index);
        }
        return value;
    }

    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value, int depth) {
        if (depth > 32) throw new IllegalArgumentException("json nesting too deep");
        if (value == null) {
            out.append("null");
        }
        else if (value instanceof String) {
            writeString(out, (String)value);
        }
        else if (value instanceof Boolean || value instanceof Number) {
            out.append(value.toString());
        }
        else if (value instanceof Map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : ((Map<?, ?>)value).entrySet()) {
                if (!first) out.append(',');
                first = false;
                writeString(out, String.valueOf(entry.getKey()));
                out.append(':');
                write(out, entry.getValue(), depth + 1);
            }
            out.append('}');
        }
        else if (value instanceof Iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : (Iterable<?>)value) {
                if (!first) out.append(',');
                first = false;
                write(out, item, depth + 1);
            }
            out.append(']');
        }
        else if (value.getClass().isArray()) {
            out.append('[');
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i > 0) out.append(',');
                write(out, java.lang.reflect.Array.get(value, i), depth + 1);
            }
            out.append(']');
        }
        else {
            writeString(out, String.valueOf(value));
        }
    }

    private static void writeString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                case '\b': out.append("\\b"); break;
                case '\f': out.append("\\f"); break;
                default:
                    if (c < 0x20) out.append(String.format("\\u%04x", (int)c));
                    else out.append(c);
            }
        }
        out.append('"');
    }

    private static final class Parser {
        private final String text;
        private int index;

        Parser(String text) {
            this.text = text;
        }

        private Object readValue(int depth) throws ParseException {
            if (depth > 32) throw new ParseException("nesting too deep");
            skipWhitespace();
            if (index >= text.length()) throw new ParseException("unexpected end");
            char c = text.charAt(index);
            switch (c) {
                case '{': return readObject(depth + 1);
                case '[': return readArray(depth + 1);
                case '"': return readString();
                case 't': expect("true"); return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null"); return null;
                default: return readNumber();
            }
        }

        private Map<String, Object> readObject(int depth) throws ParseException {
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            index++;
            skipWhitespace();
            if (peek() == '}') {
                index++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') throw new ParseException("expected object key");
                String key = readString();
                skipWhitespace();
                if (peek() != ':') throw new ParseException("expected ':'");
                index++;
                Object value = readValue(depth);
                if (map.containsKey(key)) throw new ParseException("duplicate key: " + key);
                map.put(key, value);
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    index++;
                    continue;
                }
                if (c == '}') {
                    index++;
                    return map;
                }
                throw new ParseException("expected ',' or '}'");
            }
        }

        private List<Object> readArray(int depth) throws ParseException {
            ArrayList<Object> list = new ArrayList<>();
            index++;
            skipWhitespace();
            if (peek() == ']') {
                index++;
                return list;
            }
            while (true) {
                list.add(readValue(depth));
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    index++;
                    continue;
                }
                if (c == ']') {
                    index++;
                    return list;
                }
                throw new ParseException("expected ',' or ']'");
            }
        }

        private String readString() throws ParseException {
            if (peek() != '"') throw new ParseException("expected string");
            index++;
            StringBuilder out = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (index >= text.length()) throw new ParseException("bad escape");
                    char escape = text.charAt(index++);
                    switch (escape) {
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        case 'b': out.append('\b'); break;
                        case 'f': out.append('\f'); break;
                        case '"': out.append('"'); break;
                        case '\\': out.append('\\'); break;
                        case '/': out.append('/'); break;
                        case 'u':
                            if (index + 4 > text.length()) throw new ParseException("bad unicode escape");
                            try {
                                out.append((char)Integer.parseInt(text.substring(index, index + 4), 16));
                            }
                            catch (NumberFormatException e) {
                                throw new ParseException("bad unicode escape");
                            }
                            index += 4;
                            break;
                        default:
                            throw new ParseException("bad escape");
                    }
                }
                else {
                    if (c < 0x20) throw new ParseException("control character in string");
                    out.append(c);
                }
            }
            throw new ParseException("unterminated string");
        }

        private Number readNumber() throws ParseException {
            int start = index;
            if (peek() == '-') index++;
            int digitsStart = index;
            while (index < text.length() && Character.isDigit(text.charAt(index))) index++;
            if (index == digitsStart) throw new ParseException("expected number");
            if (text.charAt(digitsStart) == '0' && index - digitsStart > 1) {
                throw new ParseException("leading zero");
            }
            boolean decimal = false;
            if (index < text.length() && text.charAt(index) == '.') {
                decimal = true;
                index++;
                int fractionStart = index;
                while (index < text.length() && Character.isDigit(text.charAt(index))) index++;
                if (index == fractionStart) throw new ParseException("expected fraction");
            }
            if (index < text.length() && (text.charAt(index) == 'e' || text.charAt(index) == 'E')) {
                decimal = true;
                index++;
                if (index < text.length() && (text.charAt(index) == '+' || text.charAt(index) == '-')) index++;
                int exponentStart = index;
                while (index < text.length() && Character.isDigit(text.charAt(index))) index++;
                if (index == exponentStart) throw new ParseException("expected exponent");
            }
            String raw = text.substring(start, index);
            try {
                return decimal ? Double.valueOf(raw) : Long.valueOf(raw);
            }
            catch (NumberFormatException e) {
                throw new ParseException("bad number");
            }
        }

        private void expect(String token) throws ParseException {
            if (!text.startsWith(token, index)) throw new ParseException("expected " + token);
            index += token.length();
        }

        private char peek() {
            return index < text.length() ? text.charAt(index) : '\0';
        }

        private void skipWhitespace() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') index++;
                else break;
            }
        }
    }
}
