package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设备指纹的不可变快照。全部字段以字符串 facts 保存：
 * 采集不到的字段直接缺席，不做默认值填充，缺失由 Condition 判为 UNKNOWN。
 */
public final class DeviceFingerprint {
    public static final String ABI = "abi";
    public static final String SOC_MODEL = "soc.model";
    public static final String BOARD = "board";
    public static final String ANDROID_API = "android.api";
    public static final String CPU_CORES = "cpu.cores";
    /** 大核数量与编号，由 CpuTopology 按实测主频算出（不是型号表）。 */
    public static final String CPU_BIG_CORES = "cpu.bigCores";
    public static final String CPU_BIG_LIST = "cpu.bigList";
    /** 至少 4 个高性能核（按实测主频从高到低取），给 32 位老游戏放宽亲和性用。 */
    public static final String CPU_PERF_LIST = "cpu.perfList";
    public static final String CPU_MAX_MHZ = "cpu.maxMhz";
    public static final String RAM_MB = "ram.mb";
    public static final String ADRENO_MODEL = "gpu.adrenoModel";
    public static final String GL_RENDERER = "gl.renderer";
    public static final String GL_VENDOR = "gl.vendor";
    public static final String GL_VERSION = "gl.version";
    public static final String VK_API_VERSION = "vk.apiVersion";
    public static final String DRIVER_NAME = "driver.name";
    public static final String DRIVER_VERSION = "driver.version";
    /** 由调用方补入容器当前选择，不属于设备自身属性。 */
    public static final String PRIMARY_DRIVER = "graphics.primaryDriver";
    /** 容器当前选择的 DXVK 分支版本；DXVK_ASYNC 只对含 async 的版本有效。 */
    public static final String DXVK_VERSION = "dxvk.version";
    /** 游戏年代预设（新建容器时由简易页写入，空 = 自定义）；只在建容器时存在。 */
    public static final String GAME_ERA = "game.era";

    private final Map<String, String> facts;
    private final long collectedAtMillis;

    public DeviceFingerprint(Map<String, String> facts, long collectedAtMillis) {
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        if (facts != null) {
            for (Map.Entry<String, String> entry : facts.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                if (entry.getValue().trim().isEmpty()) continue;
                copy.put(entry.getKey(), entry.getValue().trim());
            }
        }
        this.facts = Collections.unmodifiableMap(copy);
        this.collectedAtMillis = collectedAtMillis;
    }

    public Map<String, String> facts() { return facts; }
    public String get(String key) { return facts.containsKey(key) ? facts.get(key) : ""; }
    public boolean has(String key) { return facts.containsKey(key); }
    public long collectedAtMillis() { return collectedAtMillis; }

    /** Adreno 型号；缺失或非数字返回 0（调用方必须把 0 当作"未知"处理）。 */
    public int adrenoModel() {
        try {
            return Integer.parseInt(get(ADRENO_MODEL).trim());
        }
        catch (NumberFormatException e) {
            return 0;
        }
    }

    /** 设备侧关键字段是否齐全；缺 ABI 或 GPU 信息一律视为不完整。 */
    public boolean isComplete() {
        return has(ABI) && (has(ADRENO_MODEL) || has(GL_RENDERER));
    }

    public String toJson() {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"collectedAtMillis\":").append(collectedAtMillis).append(",\"facts\":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : facts.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(quote(entry.getKey())).append(':').append(quote(entry.getValue()));
        }
        return sb.append("}}").toString();
    }

    @SuppressWarnings("unchecked")
    public static DeviceFingerprint fromJson(String json) {
        Object parsed = RuleSet.JsonParser.parse(json);
        if (!(parsed instanceof Map)) throw new IllegalArgumentException("fingerprint json must be an object");
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object factsValue = root.get("facts");
        if (!(factsValue instanceof Map)) throw new IllegalArgumentException("missing facts object");
        LinkedHashMap<String, String> facts = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : ((Map<String, Object>) factsValue).entrySet()) {
            if (entry.getValue() != null) facts.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        long ts = 0L;
        Object tsValue = root.get("collectedAtMillis");
        if (tsValue instanceof Number) ts = ((Number) tsValue).longValue();
        return new DeviceFingerprint(facts, ts);
    }

    private static String quote(String value) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default: sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    @Override
    public String toString() {
        return "DeviceFingerprint" + facts;
    }
}
