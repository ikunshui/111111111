package com.winlator.deviceprofile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 规则表加载与校验。只解析、不应用；任何校验失败都让调用方拒绝整张表，
 * 不做"跳过坏规则继续跑"的降级。
 */
public final class RuleSet {
    public static final int SUPPORTED_SCHEMA_VERSION = 1;
    /** v0.1 禁止规则触碰的键：这些路径没有任何 dry-run 门槛。 */
    private static final Set<String> FORBIDDEN_KEYS = Collections.unmodifiableSet(new HashSet<>(
        Arrays.asList("wincomponents", "wineVersion", "drives", "wincomponents.config",
                                         "rootfs_patches", "container_pattern", "wine-install")));
    private static final Set<String> ALLOWED_COMPONENT_TYPES = Collections.unmodifiableSet(new HashSet<>(
        Arrays.asList("TURNIP", "DXVK", "VKD3D", "WINED3D")));

    /**
     * box64 单键覆盖的合法取值域，必须与 assets/box64/env_vars.json 保持一致；
     * STRONGMEM 额外允许 4（x86 TSO 仿真，见 box64 上游 docs/USAGE.md）。
     */
    private static final Map<String, Set<String>> BOX64_DOMAINS;
    /** CONTAINER_DEFAULT 允许写入的容器字段。 */
    private static final Set<String> CONTAINER_DEFAULT_KEYS = Collections.unmodifiableSet(new HashSet<>(
        Arrays.asList("box64Preset", "cpuList", "graphicsDriver")));

    /**
     * graphicsDriver 是 "vulkan,opengl" 两段式（com.winlator.container.GraphicsDrivers.parseIdentifiers）。
     * 这里保留一份不依赖 Android 的枚举副本，本包才不用为了校验去 import Context 相关类；
     * 与 GraphicsDrivers / GraphicsDriverPicker 的常量必须保持一致。
     */
    private static final Set<String> VULKAN_DRIVER_IDS = Collections.unmodifiableSet(new HashSet<>(
        Arrays.asList("turnip", "vortek", "none")));
    private static final Set<String> OPENGL_DRIVER_IDS = Collections.unmodifiableSet(new HashSet<>(
        Arrays.asList("zink", "virgl", "gladio")));

    static {
        Map<String, Set<String>> domains = new LinkedHashMap<>();
        domains.put("BOX64_DYNAREC_SAFEFLAGS", values("0", "1", "2"));
        domains.put("BOX64_DYNAREC_FASTNAN", values("0", "1"));
        domains.put("BOX64_DYNAREC_FASTROUND", values("0", "1", "2"));
        domains.put("BOX64_DYNAREC_X87DOUBLE", values("0", "1"));
        domains.put("BOX64_DYNAREC_BIGBLOCK", values("0", "1", "2", "3"));
        domains.put("BOX64_DYNAREC_STRONGMEM", values("0", "1", "2", "3", "4"));
        domains.put("BOX64_DYNAREC_FORWARD", values("0", "128", "256", "512", "1024"));
        domains.put("BOX64_DYNAREC_CALLRET", values("0", "1"));
        domains.put("BOX64_DYNAREC_WAIT", values("0", "1"));
        domains.put("BOX64_DYNAREC_NATIVEFLAGS", values("0", "1"));
        domains.put("BOX64_DYNAREC_WEAKBARRIER", values("0", "1", "2"));
        BOX64_DOMAINS = Collections.unmodifiableMap(domains);
    }

    private static Set<String> values(String... items) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(items)));
    }

    /** box64 取值域校验。降级策略复用它，避免两套取值表漂移。 */
    static boolean isBox64ValueAllowed(String key, String value) {
        Set<String> domain = BOX64_DOMAINS.get(key);
        return domain != null && domain.contains(value == null ? "" : value.trim());
    }

    /** CPU_LIST 的 key 只允许描述目标进程，写错会静默落到 BOTH，这里直接拒绝。 */
    static boolean isValidCpuListKey(String key) {
        String normalized = key == null ? "" : key.trim().toLowerCase(java.util.Locale.ENGLISH);
        return normalized.isEmpty() || normalized.equals("both") || normalized.equals("native")
            || normalized.equals("wow64") || normalized.equals("64") || normalized.equals("32");
    }

    /**
     * graphicsDriver 只接受 "vulkan驱动,opengl驱动" 两段，每一段都必须在
     * GraphicsDrivers 的合法枚举内；顺序写反（如 "virgl,vortek"）启动器会静默
     * 退回默认驱动，等于规则白写，所以这里直接判非法。
     */
    static boolean isValidGraphicsDriverValue(String value) {
        if (value == null) return false;
        String[] parts = value.split(",", -1);
        if (parts.length != 2) return false;
        String vulkan = parts[0].trim().toLowerCase(java.util.Locale.ENGLISH);
        String openGL = parts[1].trim().toLowerCase(java.util.Locale.ENGLISH);
        return VULKAN_DRIVER_IDS.contains(vulkan) && OPENGL_DRIVER_IDS.contains(openGL);
    }

    private final int schemaVersion;
    private final String rulesetId;
    private final String rulesetVersion;
    private final Confidence minConfidence;
    private final List<Rule> rules;
    private final List<String> unsupported;

    private RuleSet(int schemaVersion, String rulesetId, String rulesetVersion, Confidence minConfidence,
                    List<Rule> rules, List<String> unsupported) {
        this.schemaVersion = schemaVersion;
        this.rulesetId = rulesetId == null ? "" : rulesetId;
        this.rulesetVersion = rulesetVersion == null ? "" : rulesetVersion;
        this.minConfidence = minConfidence;
        this.rules = Collections.unmodifiableList(rules);
        this.unsupported = Collections.unmodifiableList(unsupported);
    }

    public int schemaVersion() { return schemaVersion; }
    public String rulesetId() { return rulesetId; }
    public String rulesetVersion() { return rulesetVersion; }
    public Confidence minConfidence() { return minConfidence; }
    public List<Rule> rules() { return rules; }
    public List<String> unsupported() { return unsupported; }

    public static RuleSet parse(String json) {
        Object parsed = JsonParser.parse(json);
        if (!(parsed instanceof Map)) throw new IllegalArgumentException("ruleset must be a JSON object");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;

        int schemaVersion = (int) asLong(root.get("schemaVersion"), 0);
        Confidence minConfidence = Confidence.parse(asString(root.get("minConfidence")));
        if (minConfidence == null) minConfidence = Confidence.MEDIUM;

        List<String> unsupported = new ArrayList<>();
        Object unsupportedValue = root.get("unsupported");
        if (unsupportedValue instanceof List) {
            for (Object item : (List<?>) unsupportedValue) unsupported.add(String.valueOf(item));
        }

        List<Rule> rules = new ArrayList<>();
        Object rulesValue = root.get("rules");
        if (rulesValue instanceof List) {
            for (Object item : (List<?>) rulesValue) {
                if (!(item instanceof Map)) throw new IllegalArgumentException("rule must be an object");
                rules.add(parseRule((Map<String, Object>) item));
            }
        }

        rules.sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        return new RuleSet(schemaVersion, asString(root.get("rulesetId")), asString(root.get("rulesetVersion")),
                            minConfidence, rules, unsupported);
    }

    @SuppressWarnings("unchecked")
    private static Rule parseRule(Map<String, Object> map) {
        List<Action> actions = new ArrayList<>();
        Object actionsValue = map.get("actions");
        if (actionsValue instanceof List) {
            for (Object item : (List<?>) actionsValue) {
                if (!(item instanceof Map)) throw new IllegalArgumentException("action must be an object");
                Map<String, Object> actionMap = (Map<String, Object>) item;
                Action.Kind kind = Action.parseKind(asString(actionMap.get("kind")));
                if (kind == null) throw new IllegalArgumentException("unknown action kind: " + actionMap.get("kind"));
                actions.add(new Action(kind, asString(actionMap.get("key")), asString(actionMap.get("value")),
                    asString(actionMap.get("fallback_value"))));
            }
        }

        List<String> conflictsWith = new ArrayList<>();
        Object conflictsValue = map.get("conflicts_with");
        if (conflictsValue instanceof List) {
            for (Object item : (List<?>) conflictsValue) conflictsWith.add(String.valueOf(item));
        }

        return new Rule(
            asString(map.get("id")),
            (int) asLong(map.get("priority"), 0),
            !Boolean.FALSE.equals(map.get("enabled")),
            Confidence.parse(asString(map.get("confidence_required"))),
            asString(map.get("source")),
            asString(map.get("reason")),
            parseCondition(map.get("condition")),
            actions,
            conflictsWith,
            asString(map.get("exclusive_group"))
        );
    }

    @SuppressWarnings("unchecked")
    static Condition parseCondition(Object value) {
        if (!(value instanceof Map)) throw new IllegalArgumentException("condition must be an object");
        Map<String, Object> map = (Map<String, Object>) value;
        for (String groupOp : new String[]{"all", "any", "none"}) {
            Object children = map.get(groupOp);
            if (children instanceof List) {
                List<Condition> list = new ArrayList<>();
                for (Object child : (List<?>) children) list.add(parseCondition(child));
                return Condition.group(groupOp, list);
            }
        }
        String field = asString(map.get("field"));
        String op = asString(map.get("op"));
        if (field.isEmpty() || op.isEmpty()) throw new IllegalArgumentException("leaf condition needs field and op");
        List<String> values = new ArrayList<>();
        Object rawValue = map.get("value");
        if (rawValue instanceof List) {
            for (Object item : (List<?>) rawValue) values.add(String.valueOf(item));
        }
        else if (rawValue != null) {
            values.add(String.valueOf(rawValue));
        }
        String scalar = rawValue instanceof List ? "" : asString(rawValue);
        return Condition.leaf(field, op, scalar, values);
    }

    /** 返回全部错误；非空即拒绝加载。 */
    public List<String> validate() {
        List<String> errors = new ArrayList<>();
        if (schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            errors.add("unsupported schemaVersion " + schemaVersion + " (expected " + SUPPORTED_SCHEMA_VERSION + ")");
        }
        if (rulesetId.isEmpty()) errors.add("rulesetId is empty");
        Set<String> ids = new HashSet<>();
        for (Rule rule : rules) {
            if (rule.id().isEmpty()) errors.add("rule with empty id");
            else if (!ids.add(rule.id())) errors.add("duplicate rule id: " + rule.id());
            if (rule.condition() == null) errors.add(rule.id() + ": condition is required");
            if (rule.confidenceRequired() == null) errors.add(rule.id() + ": invalid confidence_required");
            if (rule.actions().isEmpty()) errors.add(rule.id() + ": actions is empty");
            for (Action action : rule.actions()) validateAction(rule.id(), action, errors);
        }
        return errors;
    }

    private void validateAction(String ruleId, Action action, List<String> errors) {
        switch (action.kind()) {
            case ENV_SET:
                if (action.key().isEmpty()) errors.add(ruleId + ": ENV_SET needs key");
                if (action.value().isEmpty()) errors.add(ruleId + ": ENV_SET needs value");
                break;
            case ENV_APPEND:
                if (action.key().isEmpty()) errors.add(ruleId + ": ENV_APPEND needs key");
                if (action.value().isEmpty()) errors.add(ruleId + ": ENV_APPEND needs value");
                break;
            case ENV_UNSET:
                if (action.key().isEmpty()) errors.add(ruleId + ": ENV_UNSET needs key");
                break;
            case COMPONENT_PIN: {
                String type = action.key().toUpperCase(java.util.Locale.ENGLISH);
                if (!ALLOWED_COMPONENT_TYPES.contains(type)) {
                    errors.add(ruleId + ": COMPONENT_PIN type not allowed in v0.1: " + action.key());
                }
                break;
            }
            case BOX64_OVERRIDE: {
                Set<String> domain = BOX64_DOMAINS.get(action.key());
                if (domain == null) {
                    errors.add(ruleId + ": BOX64_OVERRIDE unknown key: " + action.key());
                }
                else if (!domain.contains(action.value())) {
                    errors.add(ruleId + ": BOX64_OVERRIDE value out of domain: " + action.key() + "=" + action.value());
                }
                break;
            }
            case CONTAINER_DEFAULT: {
                if (!CONTAINER_DEFAULT_KEYS.contains(action.key())) {
                    errors.add(ruleId + ": CONTAINER_DEFAULT key not allowed: " + action.key());
                }
                else if (action.value().isEmpty()) {
                    errors.add(ruleId + ": CONTAINER_DEFAULT needs value for " + action.key());
                }
                else if ("graphicsDriver".equals(action.key()) && !isValidGraphicsDriverValue(action.value())) {
                    errors.add(ruleId + ": graphicsDriver must be vulkan,opengl (e.g. vortek,virgl): " + action.value());
                }
                break;
            }
            case CPU_LIST: {
                if (!isValidCpuList(action.value())) {
                    errors.add(ruleId + ": CPU_LIST value malformed: " + action.value());
                }
                if (!isValidCpuListKey(action.key())) {
                    errors.add(ruleId + ": CPU_LIST key must be both/native/wow64: " + action.key());
                }
                break;
            }
            case WARN: {
                if (action.key().trim().isEmpty()) {
                    errors.add(ruleId + ": WARN needs a stable key (warning id)");
                }
                if (action.value().trim().isEmpty()) {
                    errors.add(ruleId + ": WARN needs the message users will read");
                }
                break;
            }
            case BLOCK:
            default:
                break;
        }
        if (!action.fallbackValue().isEmpty()) {
            // 降级值也要过取值域校验：写 768 这种非法 FORWARD 会让 box64 整段忽略。
            if (action.kind() == Action.Kind.BOX64_OVERRIDE && !isBox64ValueAllowed(action.key(), action.fallbackValue())) {
                errors.add(ruleId + ": fallback_value out of domain: " + action.key() + "=" + action.fallbackValue());
            }
            if (action.kind() == Action.Kind.CPU_LIST || action.kind() == Action.Kind.BLOCK
                || action.kind() == Action.Kind.WARN) {
                errors.add(ruleId + ": " + action.kind() + " cannot declare fallback_value");
            }
        }
        if (FORBIDDEN_KEYS.contains(action.key())) {
            errors.add(ruleId + ": key forbidden in v0.1: " + action.key());
        }
    }

    /** CPU 亲和性列表：逗号分隔的核编号，0-63，不允许重复。 */
    public static boolean isValidCpuList(String value) {
        if (value == null || value.trim().isEmpty()) return false;
        Set<String> seen = new HashSet<>();
        for (String part : value.split(",")) {
            String core = part.trim();
            if (core.isEmpty() || !core.matches("[0-9]{1,2}")) return false;
            int index;
            try {
                index = Integer.parseInt(core);
            }
            catch (NumberFormatException e) {
                return false;
            }
            if (index > 63) return false;
            if (!seen.add(core)) return false;
        }
        return true;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static long asLong(Object value, long fallback) {
        if (value instanceof Number) return ((Number) value).longValue();
        try {
            return Long.parseLong(asString(value).trim());
        }
        catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return new String(out.toByteArray(), "UTF-8");
    }

    /** 极小 JSON 解析器，只支持规则表需要的子集，避免依赖 org.json。 */
    static final class JsonParser {
        private final String text;
        private int index;

        private JsonParser(String text) { this.text = text; }

        static Object parse(String text) {
            JsonParser parser = new JsonParser(text == null ? "" : text);
            parser.skipWhitespace();
            Object value = parser.readValue();
            parser.skipWhitespace();
            if (parser.index < parser.text.length()) throw parser.error("trailing content");
            return value;
        }

        private Object readValue() {
            skipWhitespace();
            if (index >= text.length()) throw error("unexpected end");
            char c = text.charAt(index);
            switch (c) {
                case '{': return readObject();
                case '[': return readArray();
                case '"': return readString();
                case 't': expect("true"); return Boolean.TRUE;
                case 'f': expect("false"); return Boolean.FALSE;
                case 'n': expect("null"); return null;
                default: return readNumber();
            }
        }

        private Map<String, Object> readObject() {
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            index++;
            skipWhitespace();
            if (peek() == '}') { index++; return map; }
            while (true) {
                skipWhitespace();
                String key = readString();
                skipWhitespace();
                if (peek() != ':') throw error("expected ':'");
                index++;
                map.put(key, readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') { index++; continue; }
                if (c == '}') { index++; return map; }
                throw error("expected ',' or '}'");
            }
        }

        private List<Object> readArray() {
            List<Object> list = new ArrayList<>();
            index++;
            skipWhitespace();
            if (peek() == ']') { index++; return list; }
            while (true) {
                list.add(readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') { index++; continue; }
                if (c == ']') { index++; return list; }
                throw error("expected ',' or ']'");
            }
        }

        private String readString() {
            if (peek() != '"') throw error("expected string");
            index++;
            StringBuilder sb = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    char escape = text.charAt(index++);
                    switch (escape) {
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'u':
                            sb.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                            index += 4;
                            break;
                        default: throw error("bad escape");
                    }
                }
                else sb.append(c);
            }
            throw error("unterminated string");
        }

        private Object readNumber() {
            int start = index;
            while (index < text.length() && "-+.eE0123456789".indexOf(text.charAt(index)) >= 0) index++;
            String raw = text.substring(start, index);
            if (raw.isEmpty()) throw error("unexpected character");
            if (raw.contains(".") || raw.contains("e") || raw.contains("E")) return Double.valueOf(raw);
            try {
                return Long.valueOf(raw);
            }
            catch (NumberFormatException e) {
                return Double.valueOf(raw);
            }
        }

        private void expect(String word) {
            if (!text.startsWith(word, index)) throw error("expected " + word);
            index += word.length();
        }

        private char peek() {
            if (index >= text.length()) throw error("unexpected end");
            return text.charAt(index);
        }

        private void skipWhitespace() {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
        }

        private IllegalArgumentException error(String message) {
            return new IllegalArgumentException("JSON " + message + " at " + index);
        }
    }
}
