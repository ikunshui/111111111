package com.winlator.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Read-only snapshot passed to the model and to the whitelist validator.
 * Android code fills {@link #fields} / {@link #env} from a Container; the protocol layer stays pure Java.
 */
public final class AiConfigSnapshot {
    public static final String KEY_GRAPHICS_DRIVER = "graphicsDriver";
    public static final String KEY_OPENGL_DRIVER = "openglDriver";
    public static final String KEY_DXWRAPPER = "dxwrapper";
    public static final String KEY_DXVK_VERSION = "dxvkVersion";
    public static final String KEY_D8VK = "d8vk";
    public static final String KEY_RESOLUTION = "resolution";
    public static final String KEY_WINDOWS_VERSION = "windowsVersion";
    public static final String KEY_AUDIO_DRIVER = "audioDriver";
    public static final String KEY_CPU_LIST = "cpuList";
    public static final String KEY_CPU_LIST_WOW64 = "cpuListWoW64";
    public static final String KEY_CPU_AFFINITY = "cpuAffinity";
    public static final String KEY_VRAM_LIMIT_MB = "vramLimitMB";
    public static final String KEY_BOX64_PRESET = "box64Preset";
    public static final String KEY_GAME_ERA = "gameEra";
    public static final String KEY_DXWRAPPER_CONFIG = "dxwrapperConfig";
    public static final String KEY_GRAPHICS_DRIVER_CONFIG = "graphicsDriverConfig";

    public static final String PREFIX_ENV_SET = "env.set:";
    public static final String PREFIX_ENV_UNSET = "env.unset:";

    private final LinkedHashMap<String, String> fields;
    private final LinkedHashMap<String, String> env;

    public AiConfigSnapshot(Map<String, String> fields, Map<String, String> env) {
        this.fields = new LinkedHashMap<>();
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                if (entry.getKey() == null) continue;
                this.fields.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
        this.env = new LinkedHashMap<>();
        if (env != null) {
            for (Map.Entry<String, String> entry : env.entrySet()) {
                if (entry.getKey() == null) continue;
                this.env.put(entry.getKey(), entry.getValue() == null ? "" : entry.getValue());
            }
        }
    }

    public Map<String, String> fields() {
        return Collections.unmodifiableMap(fields);
    }

    public Map<String, String> env() {
        return Collections.unmodifiableMap(env);
    }

    public String get(String key) {
        return fields.containsKey(key) ? fields.get(key) : "";
    }

    public String envValue(String name) {
        return env.containsKey(name) ? env.get(name) : "";
    }

    public boolean hasEnv(String name) {
        return env.containsKey(name);
    }

    /** Current value for a whitelist change key (also handles env.set:<NAME> / env.unset:<NAME>). */
    public String currentValue(String key) {
        if (key == null) return "";
        if (key.startsWith(PREFIX_ENV_SET) || key.startsWith(PREFIX_ENV_UNSET)) {
            int colon = key.indexOf(':');
            return envValue(key.substring(colon + 1));
        }
        if (KEY_CPU_AFFINITY.equals(key)) return get(KEY_CPU_LIST);
        if (AiChangeValidator.isBox64EnvKey(key)) return envValue(key);
        return get(key);
    }

    public String fieldsAndEnvJson() {
        LinkedHashMap<String, Object> root = new LinkedHashMap<>();
        root.putAll(fields);
        root.put("env", env);
        return AiJson.stringify(root);
    }

    @SuppressWarnings("unchecked")
    public static AiConfigSnapshot fromJson(String json) {
        try {
            Object parsed = AiJson.parse(json);
            if (!(parsed instanceof Map)) throw new IllegalArgumentException("snapshot must be an object");
            Map<String, Object> root = (Map<String, Object>)parsed;
            LinkedHashMap<String, String> fields = new LinkedHashMap<>();
            LinkedHashMap<String, String> env = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : root.entrySet()) {
                if ("env".equals(entry.getKey()) && entry.getValue() instanceof Map) {
                    for (Map.Entry<?, ?> envEntry : ((Map<?, ?>)entry.getValue()).entrySet()) {
                        env.put(String.valueOf(envEntry.getKey()), string(envEntry.getValue()));
                    }
                }
                else {
                    fields.put(entry.getKey(), string(entry.getValue()));
                }
            }
            return new AiConfigSnapshot(fields, env);
        }
        catch (AiJson.ParseException e) {
            throw new IllegalArgumentException("bad snapshot json", e);
        }
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
