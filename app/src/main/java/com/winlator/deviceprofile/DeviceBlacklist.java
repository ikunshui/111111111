package com.winlator.deviceprofile;

import android.content.Context;
import android.util.Log;

import com.winlator.container.GraphicsDrivers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 设备不兼容黑名单：某些 SoC/GPU 上有"一开就崩"的选项组合。
 *
 * 和 rules.json 的分工：
 * - rules.json 负责"这台设备该用什么"（自动参数优化）；
 * - 黑名单负责"这台设备绝对不能用什么"（拦截 + 可一键修正），只做提示与建议，
 *   不在后台偷偷改用户设置 —— 改不改由用户在弹窗里点。
 *
 * 匹配条件复用 {@link Condition}，facts 就是设备指纹，两条链路的口径完全一致。
 *
 * 收录标准（严格）：只有"选了就起不来 / 一开就崩 / 永远出不了图"才进黑名单。
 * 帧率低、某个具体游戏黑屏、某类游戏跑不动 —— 这些是"不好用"，写进预设说明，不拦人。
 */
public final class DeviceBlacklist {

    private static final String TAG = "DeviceBlacklist";
    private static final String ASSET = "deviceprofile/blacklist.json";

    /** 一条命中项：告诉 UI "哪个字段、当前值、为什么要改、改成什么"。 */
    public static final class Issue {
        public final String id;
        public final String field;
        public final String slot;
        public final String currentValue;
        public final String suggestValue;
        public final String title;
        public final String detail;

        Issue(String id, String field, String slot, String currentValue, String suggestValue,
              String title, String detail) {
            this.id = id;
            this.field = field == null ? "" : field;
            this.slot = slot == null ? "" : slot;
            this.currentValue = currentValue == null ? "" : currentValue;
            this.suggestValue = suggestValue == null ? "" : suggestValue;
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
        }

        /** 给弹窗用的一行摘要：Mali 用 Zink 会直接崩 → 改为 vortek,gladio */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(title);
            if (!suggestValue.isEmpty()) sb.append("  →  改成 ").append(suggestValue);
            return sb.toString();
        }
    }

    private static List<Entry> cached;
    private static boolean loadFailed;

    private DeviceBlacklist() {}

    /** 一条黑名单规则，解析后只读。 */
    private static final class Entry {
        String id;
        Condition when;
        String field;
        String slot;
        List<String> forbidden;
        String suggest;
        String title;
        String detail;
    }

    /**
     * 检查容器当前选择是否命中黑名单。
     *
     * @param graphicsDriver 容器里的 "vulkan,opengl" 复合值
     * @param d8vk           "1"/"0"，未知可传 "1"（默认开）
     */
    public static List<Issue> check(Context context, String graphicsDriver, String d8vk) {
        Map<String, String> facts = new LinkedHashMap<>();
        try {
            DeviceFingerprint fingerprint = DeviceProfileService.getFingerprint(context);
            if (fingerprint != null) facts.putAll(fingerprint.facts());
        }
        catch (Throwable e) {
            Log.w(TAG, "cannot read fingerprint for blacklist", e);
        }

        Map<String, String> values = new LinkedHashMap<>();
        values.put("graphicsDriver", graphicsDriver == null ? "" : graphicsDriver);
        values.put("d8vk", d8vk == null ? "1" : d8vk);

        // 内建规则不依赖 json，即使设备黑名单加载失败也要生效。
        List<Entry> entries = entries(context);

        List<Issue> issues = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.when == null || entry.field.isEmpty() || entry.forbidden.isEmpty()) continue;
            if (entry.when.test(facts) != Condition.Match.TRUE) continue;

            String current = values.containsKey(entry.field) ? values.get(entry.field) : "";
            String matched = matchedToken(entry, current);
            if (matched == null) continue;

            issues.add(new Issue(entry.id, entry.field, entry.slot, current, entry.suggest,
                entry.title, entry.detail));
        }

        // 2026-12-13 曾有过一条内建规则「Turnip + Gladio → 黑屏只剩声音」，已删除。原因：
        // 它来自《圣安地列斯》（老 3D）一轮对照，但那只是"这套组合跑不动这个 3D 游戏"，
        // 当天用《心跳文学部》（Ren'Py / 2D）实测 Turnip + Gladio 完全正常，能进主菜单。
        // 黑名单的口径是"这台设备上确定一开就崩、一点都用不了"，
        // "某个游戏类型下不好用"属于预设/说明的范畴，不能拿去拦所有人的容器保存。
        // 老 3D 游戏改用 Vortek + Gladio 的建议写在怀旧档的预设说明里（见 strings 的 game_era_note_retro）。
        return issues;
    }

    /** 返回命中的具体取值，没命中返回 null。 */
    private static String matchedToken(Entry entry, String currentValue) {
        if ("graphicsDriver".equals(entry.field)) {
            String[] parts = GraphicsDrivers.parseIdentifiers(currentValue);
            String slotValue = "opengl".equalsIgnoreCase(entry.slot) ? parts[1] : parts[0];
            for (String forbidden : entry.forbidden) {
                if (forbidden.equalsIgnoreCase(slotValue)) return slotValue;
            }
            return null;
        }
        for (String forbidden : entry.forbidden) {
            if (forbidden.equalsIgnoreCase(currentValue)) return currentValue;
        }
        return null;
    }

    /**
     * 把所有建议合成一个新的 graphicsDriver 值：只替换命中项所属的那一段，
     * 另一段保持用户原来的选择。
     */
    public static String applySuggestions(List<Issue> issues, String graphicsDriver) {
        String[] parts = GraphicsDrivers.parseIdentifiers(graphicsDriver);
        String vulkan = parts[0];
        String openGL = parts[1];
        for (Issue issue : issues) {
            if (!"graphicsDriver".equals(issue.field) || issue.suggestValue.isEmpty()) continue;
            String[] suggest = GraphicsDrivers.parseIdentifiers(issue.suggestValue);
            if ("opengl".equalsIgnoreCase(issue.slot)) openGL = suggest[1];
            else vulkan = suggest[0];
        }
        return vulkan + "," + openGL;
    }

    /** 建议后的 D8VK 开关；没有相关条目就原样返回。 */
    public static String applyD8VK(List<Issue> issues, String d8vk) {
        String value = d8vk == null ? "1" : d8vk;
        for (Issue issue : issues) {
            if ("d8vk".equals(issue.field) && !issue.suggestValue.isEmpty()) value = issue.suggestValue;
        }
        return value;
    }

    public static boolean hasD8VKIssue(List<Issue> issues) {
        for (Issue issue : issues) if ("d8vk".equals(issue.field)) return true;
        return false;
    }

    /** 把多条 issue 拼成弹窗正文。 */
    public static String describe(List<Issue> issues) {
        StringBuilder sb = new StringBuilder();
        sb.append("部分设置与你的设备不兼容，启动就爆炸！请更改：\n");
        int index = 1;
        for (Issue issue : issues) {
            sb.append('\n').append(index++).append(". ").append(issue.title).append('\n');
            if (!issue.detail.isEmpty()) sb.append("   ").append(issue.detail).append('\n');
            if (!issue.suggestValue.isEmpty()) {
                sb.append("   建议：").append(issue.currentValue).append(" → ").append(issue.suggestValue);
                if (!issue.slot.isEmpty()) sb.append("（只改 ").append(issue.slot).append(" 段）");
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    // ---- 加载 ----

    private static synchronized List<Entry> entries(Context context) {
        if (cached != null) return cached;
        if (loadFailed) return Collections.emptyList();
        try {
            String json = RuleSet.readAll(context.getAssets().open(ASSET));
            Object parsed = RuleSet.JsonParser.parse(json);
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) parsed;
            Object list = root.get("entries");
            List<Entry> result = new ArrayList<>();
            if (list instanceof List) {
                for (Object item : (List<?>) list) {
                    if (!(item instanceof Map)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> map = (Map<String, Object>) item;
                    if (Boolean.FALSE.equals(map.get("enabled"))) continue;
                    Entry entry = new Entry();
                    entry.id = asString(map.get("id"));
                    entry.field = asString(map.get("field"));
                    entry.slot = asString(map.get("slot"));
                    entry.suggest = asString(map.get("suggest"));
                    entry.title = asString(map.get("title"));
                    entry.detail = asString(map.get("detail"));
                    entry.forbidden = asStringList(map.get("forbidden"));
                    try {
                        entry.when = RuleSet.parseCondition(map.get("when"));
                    }
                    catch (IllegalArgumentException bad) {
                        // 单条写坏不能拖垮整张黑名单：跳过并记账，其余条目照常拦截。
                        DeviceProfileFileLogger.warn(DeviceProfileFileLogger.RULES,
                            "blacklist entry skipped (bad when): " + entry.id);
                        continue;
                    }
                    if (entry.field.isEmpty() || entry.forbidden.isEmpty()) {
                        DeviceProfileFileLogger.warn(DeviceProfileFileLogger.RULES,
                            "blacklist entry skipped (no field/forbidden): " + entry.id);
                        continue;
                    }
                    result.add(entry);
                }
            }
            cached = Collections.unmodifiableList(result);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.RULES,
                "blacklist loaded: entries=" + result.size() + " version=" + asString(root.get("listVersion")));
            return cached;
        }
        catch (Throwable e) {
            loadFailed = true;
            Log.w(TAG, "blacklist unavailable: " + ASSET, e);
            DeviceProfileFileLogger.error(DeviceProfileFileLogger.RULES, "blacklist load failed: " + ASSET, e);
            return Collections.emptyList();
        }
    }

    /** 规则表变更后（换机、清数据）允许重新加载。 */
    public static synchronized void invalidate() {
        cached = null;
        loadFailed = false;
    }

    private static List<String> asStringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                String text = asString(item).trim().toLowerCase(Locale.ENGLISH);
                if (!text.isEmpty()) result.add(text);
            }
        }
        else {
            String text = asString(value).trim().toLowerCase(Locale.ENGLISH);
            if (!text.isEmpty()) result.add(text);
        }
        return result;
    }

    private static String asString(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
