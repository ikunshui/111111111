package com.winlator.ai;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Whitelist gate for every AI-proposed change. Nothing reaches Container.apply() without passing here.
 */
public final class AiChangeValidator {
    public static final int MAX_CHANGES = 8;
    public static final int MAX_REASON_CHARS = 500;
    public static final double MIN_AUTO_CONFIDENCE = 0.55;

    public static final String ENV_SET = AiConfigSnapshot.PREFIX_ENV_SET;
    public static final String ENV_UNSET = AiConfigSnapshot.PREFIX_ENV_UNSET;

    private static final Set<String> SCALAR_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
        AiConfigSnapshot.KEY_GRAPHICS_DRIVER,
        AiConfigSnapshot.KEY_OPENGL_DRIVER,
        AiConfigSnapshot.KEY_DXWRAPPER,
        AiConfigSnapshot.KEY_DXVK_VERSION,
        AiConfigSnapshot.KEY_D8VK,
        AiConfigSnapshot.KEY_RESOLUTION,
        AiConfigSnapshot.KEY_WINDOWS_VERSION,
        AiConfigSnapshot.KEY_AUDIO_DRIVER,
        AiConfigSnapshot.KEY_CPU_LIST,
        AiConfigSnapshot.KEY_CPU_LIST_WOW64,
        AiConfigSnapshot.KEY_CPU_AFFINITY,
        AiConfigSnapshot.KEY_VRAM_LIMIT_MB
    )));

    private static final Set<String> BOX64_ENV_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
        "BOX64_DYNAREC_BIGBLOCK",
        "BOX64_DYNAREC_FORWARD",
        "BOX64_DYNAREC_CALLRET",
        "BOX64_DYNAREC_STRONGMEM",
        "BOX64_DYNAREC_SAFEFLAGS",
        "BOX64_DYNAREC_X87DOUBLE"
    )));

    private static final Map<String, Set<String>> ENV_DOMAINS;
    static {
        LinkedHashMap<String, Set<String>> domains = new LinkedHashMap<>();
        domains.put("BOX64_DYNAREC_BIGBLOCK", set("0", "1", "2", "3"));
        domains.put("BOX64_DYNAREC_FORWARD", set("0", "128", "256", "512", "1024"));
        domains.put("BOX64_DYNAREC_CALLRET", set("0", "1"));
        domains.put("BOX64_DYNAREC_STRONGMEM", set("0", "1", "2", "3", "4"));
        domains.put("BOX64_DYNAREC_SAFEFLAGS", set("0", "1", "2"));
        domains.put("BOX64_DYNAREC_X87DOUBLE", set("0", "1"));
        ENV_DOMAINS = Collections.unmodifiableMap(domains);
    }

    private static final Set<String> VULKAN_DRIVERS = set("turnip", "vortek", "none");
    private static final Set<String> OPENGL_DRIVERS = set("zink", "virgl", "gladio");
    private static final Set<String> DXWRAPPERS = set("wined3d", "dxvk");
    private static final Set<String> DXVK_VERSIONS = set(
        "1.10.3", "1.10.3-async", "2.3.1", "2.3.1-async", "2.4.1", "2.4.1-async");
    private static final Set<String> WINDOWS_VERSIONS = set(
        "win11", "win10", "win81", "win8", "win2008r2", "win7",
        "win2008", "vista", "win2003", "winxp64", "winxp", "win2k");
    private static final Set<String> AUDIO_DRIVERS = set("alsa", "pulseaudio");

    private AiChangeValidator() {}

    public static boolean isBox64EnvKey(String key) {
        return key != null && BOX64_ENV_KEYS.contains(key);
    }

    public static Set<String> allowedEnvironmentKeys() {
        return BOX64_ENV_KEYS;
    }

    public static Set<String> allowedScalarKeys() {
        return SCALAR_KEYS;
    }

    /**
     * Validate a complete list from model output. Any invalid entry rejects the whole list.
     * Exact no-ops (before == after) are dropped instead of being treated as changes.
     */
    public static List<AiChange> validateChanges(List<AiChange> rawChanges, AiConfigSnapshot snapshot, int maxCores) throws AiValidationException {
        if (rawChanges == null) return new ArrayList<>();
        if (rawChanges.size() > MAX_CHANGES) throw new AiValidationException("changes 超过上限 " + MAX_CHANGES);
        if (snapshot == null) throw new AiValidationException("缺少容器配置快照");
        int cores = Math.max(1, maxCores);
        ArrayList<AiChange> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (AiChange raw : rawChanges) {
            if (raw == null) throw new AiValidationException("change 为空");
            String key = raw.key.trim();
            String before = raw.before.trim();
            String after = raw.after.trim();
            String reason = raw.reason.trim();
            if (key.isEmpty() || key.length() > 96) throw new AiValidationException("非法 key");
            if (before.length() > 512 || after.length() > 512) throw new AiValidationException("值过长");
            if (reason.isEmpty() || reason.length() > MAX_REASON_CHARS) throw new AiValidationException("reason 缺失或过长");
            if (!seen.add(key)) throw new AiValidationException("重复修改同一 key: " + key);

            String normalizedKey = normalizeKey(key);
            String normalizedAfter = normalizeAndValidateValue(normalizedKey, after, snapshot, cores);
            String current = snapshot.currentValue(normalizedKey);
            if (!before.equals(current)) {
                throw new AiValidationException("before 与当前配置不一致: " + normalizedKey);
            }
            if (normalizedAfter.equals(current)) continue;
            result.add(new AiChange(normalizedKey, current, normalizedAfter, reason));
        }
        return result;
    }

    /** Returns a canonical key, or throws when the key is outside the whitelist. */
    public static String normalizeKey(String rawKey) throws AiValidationException {
        String key = rawKey == null ? "" : rawKey.trim();
        if (SCALAR_KEYS.contains(key) || BOX64_ENV_KEYS.contains(key)) return key;
        if (key.startsWith(ENV_SET) || key.startsWith(ENV_UNSET)) {
            String name = key.substring(key.indexOf(':') + 1).trim();
            if (!BOX64_ENV_KEYS.contains(name)) {
                throw new AiValidationException("env 变量不在白名单: " + name);
            }
            return key.startsWith(ENV_SET) ? ENV_SET + name : ENV_UNSET + name;
        }
        throw new AiValidationException("非白名单 key: " + key);
    }

    public static String normalizeAndValidateValue(String key, String value, AiConfigSnapshot snapshot, int maxCores) throws AiValidationException {
        String after = value == null ? "" : value.trim();
        if (after.length() > 512) throw new AiValidationException("值过长");

        if (key.startsWith(ENV_SET) || key.startsWith(ENV_UNSET)) {
            String name = key.substring(key.indexOf(':') + 1);
            if (key.startsWith(ENV_UNSET)) {
                if (!after.isEmpty()) throw new AiValidationException("env.unset 的 after 必须为空字符串");
                return "";
            }
            return validateEnvValue(name, after);
        }
        if (BOX64_ENV_KEYS.contains(key)) return validateEnvValue(key, after);

        switch (key) {
            case AiConfigSnapshot.KEY_GRAPHICS_DRIVER: {
                String[] parts = after.split(",", -1);
                if (parts.length != 2) throw new AiValidationException("graphicsDriver 必须形如 vulkan,opengl");
                String vulkan = parts[0].trim().toLowerCase(Locale.ROOT);
                String opengl = parts[1].trim().toLowerCase(Locale.ROOT);
                if (!VULKAN_DRIVERS.contains(vulkan) || !OPENGL_DRIVERS.contains(opengl)) {
                    throw new AiValidationException("graphicsDriver 驱动不在白名单");
                }
                return vulkan + "," + opengl;
            }
            case AiConfigSnapshot.KEY_OPENGL_DRIVER: {
                String opengl = after.toLowerCase(Locale.ROOT);
                if (!OPENGL_DRIVERS.contains(opengl)) throw new AiValidationException("openglDriver 非法");
                return opengl;
            }
            case AiConfigSnapshot.KEY_DXWRAPPER: {
                String wrapper = after.toLowerCase(Locale.ROOT);
                if (!DXWRAPPERS.contains(wrapper)) throw new AiValidationException("dxwrapper 非法");
                return wrapper;
            }
            case AiConfigSnapshot.KEY_DXVK_VERSION: {
                String version = after.toLowerCase(Locale.ROOT);
                if (!DXVK_VERSIONS.contains(version)) throw new AiValidationException("dxvkVersion 非法");
                if (!"dxvk".equalsIgnoreCase(snapshot.get(AiConfigSnapshot.KEY_DXWRAPPER))) {
                    throw new AiValidationException("当前 DX 包装器不是 DXVK，不能改 dxvkVersion");
                }
                return version;
            }
            case AiConfigSnapshot.KEY_D8VK:
                if (!after.equals("0") && !after.equals("1")) throw new AiValidationException("d8vk 只能是 0 或 1");
                return after;
            case AiConfigSnapshot.KEY_RESOLUTION: {
                String[] parts = after.toLowerCase(Locale.ROOT).split("x", -1);
                if (parts.length != 2 || !parts[0].matches("[0-9]{2,5}") || !parts[1].matches("[0-9]{2,5}")) {
                    throw new AiValidationException("分辨率格式非法");
                }
                int width = Integer.parseInt(parts[0]);
                int height = Integer.parseInt(parts[1]);
                if (width < 160 || height < 160 || width > 7680 || height > 7680
                    || (width & 1) != 0 || (height & 1) != 0) {
                    throw new AiValidationException("分辨率越界或不是偶数");
                }
                return width + "x" + height;
            }
            case AiConfigSnapshot.KEY_WINDOWS_VERSION: {
                String version = after.toLowerCase(Locale.ROOT);
                if (!WINDOWS_VERSIONS.contains(version)) throw new AiValidationException("windowsVersion 非法");
                return version;
            }
            case AiConfigSnapshot.KEY_AUDIO_DRIVER: {
                String driver = after.toLowerCase(Locale.ROOT);
                if (!AUDIO_DRIVERS.contains(driver)) throw new AiValidationException("audioDriver 非法");
                return driver;
            }
            case AiConfigSnapshot.KEY_CPU_LIST:
            case AiConfigSnapshot.KEY_CPU_LIST_WOW64:
            case AiConfigSnapshot.KEY_CPU_AFFINITY:
                return normalizeCpuList(after, maxCores);
            case AiConfigSnapshot.KEY_VRAM_LIMIT_MB: {
                if (!after.matches("[0-9]{1,5}")) throw new AiValidationException("vramLimitMB 必须是整数");
                int mb = Integer.parseInt(after);
                if (mb != 0 && (mb < 256 || mb > 65536)) throw new AiValidationException("vramLimitMB 越界");
                return String.valueOf(mb);
            }
            default:
                throw new AiValidationException("非白名单 key: " + key);
        }
    }

    private static String validateEnvValue(String name, String value) throws AiValidationException {
        Set<String> domain = ENV_DOMAINS.get(name);
        if (domain == null) throw new AiValidationException("env 变量不在白名单: " + name);
        String normalized = value.trim();
        if (!domain.contains(normalized)) {
            throw new AiValidationException(name + " 取值越界: " + normalized);
        }
        return normalized;
    }

    private static String normalizeCpuList(String value, int maxCores) throws AiValidationException {
        if (value.isEmpty()) throw new AiValidationException("CPU 亲和性不能为空");
        String[] parts = value.split(",", -1);
        if (parts.length > maxCores) throw new AiValidationException("CPU 核心数量越界");
        LinkedHashSet<Integer> ids = new LinkedHashSet<>();
        for (String part : parts) {
            String item = part.trim();
            if (!item.matches("[0-9]{1,2}")) throw new AiValidationException("CPU 核心编号非法: " + item);
            int id = Integer.parseInt(item);
            if (id < 0 || id >= maxCores) throw new AiValidationException("CPU 核心编号越界: " + id);
            if (!ids.add(id)) throw new AiValidationException("CPU 核心编号重复: " + id);
        }
        StringBuilder out = new StringBuilder();
        for (int id : ids) {
            if (out.length() > 0) out.append(',');
            out.append(id);
        }
        return out.toString();
    }

    private static Set<String> set(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
}
