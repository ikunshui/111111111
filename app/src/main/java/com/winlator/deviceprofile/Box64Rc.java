package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * box64 rc 文件的单键注入（纯 Java，可离线自检）。
 *
 * 为什么必须写 rc 而不是环境变量：box64 的优先级是 ~/.box64rc &gt; /etc/box64.box64rc &gt; env，
 * 环境变量在有 rc 的情况下会被静默覆盖。
 *
 * 约定：
 *  - 全局段放在第一条 [section] 之前：box64 按文件顺序应用匹配段、后写覆盖先写，
 *    放最前面才能让 per-exe 段（如 [witcher3.exe]）覆盖设备规则，而不是反过来；
 *  - 已有 [*] 段就插到该段头部，不整体放弃；
 *  - 该段已经声明过的键不覆盖（用户手改优先），记进 keptByUser；
 *  - 写完回读确认，verified 为回读结果，供调用方记日志。
 */
public final class Box64Rc {
    public static final String GLOBAL_SECTION = "*";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Result {
        public final boolean existingSection;
        public final List<String> injected;
        public final List<String> keptByUser;
        /** force 模式下被强行改写的用户值，形如 KEY=旧值->新值。 */
        public final List<String> overriddenByForce;
        public final boolean verified;

        Result(boolean existingSection, List<String> injected, List<String> keptByUser,
               List<String> overriddenByForce, boolean verified) {
            this.existingSection = existingSection;
            this.injected = Collections.unmodifiableList(new ArrayList<>(injected));
            this.keptByUser = Collections.unmodifiableList(new ArrayList<>(keptByUser));
            this.overriddenByForce = Collections.unmodifiableList(new ArrayList<>(overriddenByForce));
            this.verified = verified;
        }

        public boolean changed() { return !injected.isEmpty() || !overriddenByForce.isEmpty(); }

        @Override
        public String toString() {
            return "existingSection=" + existingSection + " injected=" + injected
                + " keptByUser=" + keptByUser + " forced=" + overriddenByForce + " verified=" + verified;
        }
    }

    private Box64Rc() {}

    public static Result inject(File rcFile, Map<String, String> desired) throws IOException {
        return inject(rcFile, desired, false);
    }

    /**
     * @param force 熔断降级时必须为 true：否则用户在 [*] 段手写过的键会被"用户优先"保留，
     *              降级值静默失效——日志显示已降级，box64 读到的还是崩溃时的激进值。
     */
    public static Result inject(File rcFile, Map<String, String> desired, boolean force) throws IOException {
        Map<String, String> wanted = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : desired.entrySet()) {
            if (entry.getKey() == null || entry.getKey().trim().isEmpty()) continue;
            if (entry.getValue() == null || entry.getValue().trim().isEmpty()) continue;
            wanted.put(entry.getKey().trim(), entry.getValue().trim());
        }
        List<String> injected = new ArrayList<>();
        List<String> keptByUser = new ArrayList<>();
        List<String> overridden = new ArrayList<>();
        if (wanted.isEmpty()) {
            return new Result(hasSection(read(rcFile), GLOBAL_SECTION), injected, keptByUser, overridden, true);
        }

        String original = read(rcFile);
        boolean existingSection = hasSection(original, GLOBAL_SECTION);
        String updated;
        if (existingSection) {
            String base = force ? forceReplaceInSection(original, GLOBAL_SECTION, wanted, overridden) : original;
            Map<String, String> already = sectionValues(base, GLOBAL_SECTION);
            updated = insertIntoSection(base, GLOBAL_SECTION, wanted, already, injected, keptByUser);
            // 被 force 改写的键在 insertIntoSection 里已存在，会被记成 keptByUser，这里剔除误报。
            for (int i = keptByUser.size() - 1; i >= 0; i--) {
                String entry = keptByUser.get(i);
                int eq = entry.indexOf('=');
                if (eq <= 0) continue;
                String key = entry.substring(0, eq);
                if (sameValue(wanted.get(key), entry.substring(eq + 1))) keptByUser.remove(i);
            }
        }
        else {
            updated = insertGlobalSection(original, GLOBAL_SECTION, wanted, injected);
        }

        boolean verified = true;
        // force 改写不产生 injected 条目，但同样必须落盘并回读校验。
        if (!injected.isEmpty() || !overridden.isEmpty()) {
            write(rcFile, updated);
            List<String> checkKeys = new ArrayList<>(injected);
            for (String forced : overridden) {
                int eq = forced.indexOf('=');
                if (eq > 0) checkKeys.add(forced.substring(0, eq));
            }
            verified = sectionMatches(read(rcFile), GLOBAL_SECTION, wanted, checkKeys);
        }
        return new Result(existingSection, injected, keptByUser, overridden, verified);
    }

    public static boolean hasSection(String text, String section) {
        for (String line : splitLines(text)) {
            if (line.trim().equalsIgnoreCase("["+section+"]")) return true;
        }
        return false;
    }

    /** 解析 [section] 段内的 key=value。 */
    public static Map<String, String> sectionValues(String text, String section) {
        Map<String, String> values = new HashMap<>();
        boolean inSection = false;
        for (String line : splitLines(text)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inSection = trimmed.equalsIgnoreCase("["+section+"]");
                continue;
            }
            if (!inSection || trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            values.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
        }
        return values;
    }

    /** 把 [section] 内已声明键的值改成 desired 的值，记录被改写的旧值。 */
    static String forceReplaceInSection(String text, String section, Map<String, String> desired, List<String> overridden) {
        StringBuilder sb = new StringBuilder();
        boolean inSection = false;
        for (String line : splitLines(text)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                inSection = trimmed.equalsIgnoreCase("["+section+"]");
                sb.append(line).append('\n');
                continue;
            }
            if (inSection && !trimmed.isEmpty() && !trimmed.startsWith("#") && !trimmed.startsWith(";")) {
                int eq = trimmed.indexOf('=');
                if (eq > 0) {
                    String key = trimmed.substring(0, eq).trim();
                    String value = desired.get(key);
                    if (value != null) {
                        String old = trimmed.substring(eq + 1).trim();
                        if (!old.equals(value)) overridden.add(key + "=" + old + "->" + value);
                        sb.append(key).append('=').append(value).append('\n');
                        continue;
                    }
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static boolean sameValue(String value, String other) {
        return value != null && other != null && value.trim().equals(other.trim());
    }

    /** 在 [section] 标题行后插入缺失的键；已声明的键不覆盖。 */
    static String insertIntoSection(String text, String section, Map<String, String> desired,
                                    Map<String, String> already, List<String> injected, List<String> keptByUser) {
        StringBuilder sb = new StringBuilder();
        boolean inserted = false;
        for (String line : splitLines(text)) {
            sb.append(line).append('\n');
            if (inserted) continue;
            if (!line.trim().equalsIgnoreCase("["+section+"]")) continue;
            inserted = true;
            for (Map.Entry<String, String> entry : desired.entrySet()) {
                String key = entry.getKey();
                if (already.containsKey(key)) {
                    keptByUser.add(key + "=" + already.get(key));
                    continue;
                }
                sb.append(key).append('=').append(entry.getValue()).append('\n');
                injected.add(key);
            }
        }
        if (!inserted) return insertGlobalSection(text, section, desired, injected);
        return sb.toString();
    }

    /** 无 [*] 段时，在第一条 [section] 之前插入全局段；文件里没有任何段则追加到末尾。 */
    static String insertGlobalSection(String text, String section, Map<String, String> desired, List<String> injected) {
        StringBuilder sb = new StringBuilder();
        boolean inserted = false;
        for (String line : splitLines(text)) {
            String trimmed = line.trim();
            if (!inserted && trimmed.startsWith("[") && trimmed.endsWith("]")) {
                sb.append('[').append(section).append("]\n");
                for (Map.Entry<String, String> entry : desired.entrySet()) {
                    sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
                    injected.add(entry.getKey());
                }
                sb.append('\n');
                inserted = true;
            }
            sb.append(line).append('\n');
        }
        if (!inserted) {
            // 文件里一个段都没有：直接追加在末尾
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
            sb.append('[').append(section).append("]\n");
            for (Map.Entry<String, String> entry : desired.entrySet()) {
                sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
                injected.add(entry.getKey());
            }
        }
        return sb.toString();
    }

    /** 回读校验：段内每个被注入的键都存在且值相等。 */
    static boolean sectionMatches(String text, String section, Map<String, String> desired, List<String> injected) {
        Map<String, String> values = sectionValues(text, section);
        for (String key : injected) {
            String wanted = desired.get(key);
            if (wanted == null) return false;
            if (!wanted.equals(values.get(key))) return false;
        }
        return true;
    }

    private static String[] splitLines(String text) {
        return (text == null ? "" : text).split("\n", -1);
    }

    private static String read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
            return new String(out.toByteArray(), UTF8);
        }
    }

    private static void write(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(UTF8));
            out.flush();
        }
    }
}
