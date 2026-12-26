package com.winlator.deviceprofile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CPU 拓扑与 4 核亲和性选择。
 *
 * 规则：优先凑够 4 个性能核；没有 4 个可凑的核心时选全部核心；不硬编码核心号。
 * 主频 / cpu_capacity 只用于“实际拓扑”分类，不是 SoC 型号表。
 *
 * 选择策略：
 * - 2 核或 4 核：全部核心；
 * - 同构（只有一个性能层）或检测失败：全核，不限制；
 * - 纯小核 / <=2 核：全核硬跑，并返回 {@link #LOW_PERF_WARNING}；
 * - 有三层（超大核/大核/小核）：优先 2 个超大核（不足用大核顶），再取到 4 个；
 * - 只有大核+小核（没有超大核层）：从大核层开始取到 4 个，不够再用小核补；
 * - 没有小核：优先 2 个超大核（不足用大核顶），再取大核，凑够 4 个。
 *
 * 所有返回的核心编号都来自实际读到的核心列表，保证不会越界。
 */
public final class CpuTopology {

    public static final String SYSFS_CPU_ROOT = "/sys/devices/system/cpu";

    public static final int TARGET_CORES = 4;
    /** capacity 是 Android 归一化相对性能值；低于最高核这个比例视为小核。 */
    private static final double LITTLE_CAPACITY_RATIO = 0.65;
    /** 没有 cpu_capacity 时退回主频；低频簇低于最高主频这个比例视为小核。 */
    private static final double LITTLE_FREQ_RATIO = 0.80;
    /** 最高主频不超过它时，按低性能/纯小核处理（下发 WARN）。 */
    private static final long LOW_PERF_MAX_KHZ = 2_000_000L;

    public static final String LOW_PERF_WARNING =
        "你嘞个仙人手机性能好㞗卵低哟，嘞个卵烂板板想耍3D游戏还低不到找个矮东摔了";

    /** 一个核心的编号、主频与可选的 cpu_capacity。 */
    public static final class Core {
        public final int index;
        public final long maxFreqKhz;
        /** 0 = sysfs 没提供 cpu_capacity。 */
        public final int capacity;

        Core(int index, long maxFreqKhz, int capacity) {
            this.index = index;
            this.maxFreqKhz = maxFreqKhz;
            this.capacity = capacity;
        }

        long metric(boolean useCapacity) {
            return useCapacity ? capacity : maxFreqKhz;
        }

        @Override
        public String toString() {
            return "cpu" + index + "@" + (maxFreqKhz / 1000) + "MHz"
                + (capacity > 0 ? "/cap" + capacity : "");
        }
    }

    private static final class Tier {
        final long metric;
        final List<Core> cores = new ArrayList<>();

        Tier(long metric) {
            this.metric = metric;
        }
    }

    private final List<Core> cores;
    private final List<Core> selected;
    private final List<Tier> tiers;
    private final boolean useCapacity;
    private final boolean lowPerformance;

    private CpuTopology(List<Core> cores) {
        this.cores = Collections.unmodifiableList(new ArrayList<>(cores));
        boolean allCap = !cores.isEmpty();
        for (Core core : cores) if (core.capacity <= 0) { allCap = false; break; }
        this.useCapacity = allCap;
        this.tiers = buildTiers(this.cores, useCapacity);
        this.lowPerformance = !this.cores.isEmpty()
            && (this.cores.size() <= 2 || maxFreqKhz(this.cores) <= LOW_PERF_MAX_KHZ);
        this.selected = Collections.unmodifiableList(lowPerformance
            ? new ArrayList<>(this.cores)
            : select(this.cores, this.tiers, useCapacity));
    }

    public static CpuTopology empty() {
        return new CpuTopology(new ArrayList<>());
    }

    public static CpuTopology read() {
        return read(new File(SYSFS_CPU_ROOT), 64);
    }

    public static CpuTopology read(File cpuRoot, int maxCores) {
        List<Core> found = new ArrayList<>();
        if (cpuRoot == null || !cpuRoot.isDirectory()) return empty();
        int limit = Math.max(1, Math.min(maxCores, 256));
        for (int i = 0; i < limit; i++) {
            File dir = new File(cpuRoot, "cpu" + i);
            long khz = readLong(new File(new File(dir, "cpufreq"), "cpuinfo_max_freq"));
            if (khz <= 0) continue;
            int capacity = (int)Math.min(Integer.MAX_VALUE, readLong(new File(dir, "cpu_capacity")));
            found.add(new Core(i, khz, Math.max(0, capacity)));
        }
        return new CpuTopology(found);
    }

    public List<Core> cores() {
        return cores;
    }

    public int coreCount() {
        return cores.size();
    }

    public int selectedCoreCount() {
        return selected.size();
    }

    public long maxFreqMhz() {
        return maxFreqKhz(cores) / 1000;
    }

    /** 这一段是目标亲和性列表，按核编号升序；读不到拓扑时返回空串。 */
    public String affinityCoreCsv() {
        if (selected.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Core core : selected) {
            if (sb.length() > 0) sb.append(',');
            sb.append(core.index);
        }
        return sb.toString();
    }

    /** 相对拓扑的“全核”列表（不包含读不到的核）。 */
    public String allCoreCsv() {
        if (cores.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Core core : cores) {
            if (sb.length() > 0) sb.append(',');
            sb.append(core.index);
        }
        return sb.toString();
    }

    /** 纯小核 / <=2 核时返回原文 WARN，否则返回空串。 */
    public String lowPerformanceWarning() {
        return lowPerformance ? LOW_PERF_WARNING : "";
    }

    public boolean isLowPerformance() {
        return lowPerformance;
    }

    /** 日志/UI 摘要。 */
    public String describe() {
        if (cores.isEmpty()) return "cpu topology: unavailable (sysfs not readable)";
        StringBuilder sb = new StringBuilder("cpu topology: cores=").append(cores.size())
            .append(" tiers=").append(tiers.size())
            .append(" selected=").append(affinityCoreCsv())
            .append(" maxMhz=").append(maxFreqMhz())
            .append(" layout=[");
        for (int i = 0; i < cores.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(cores.get(i));
        }
        sb.append(']');
        if (lowPerformance) sb.append(" lowPerformance=true");
        return sb.toString();
    }

    private static long maxFreqKhz(List<Core> cores) {
        long max = 0;
        for (Core core : cores) max = Math.max(max, core.maxFreqKhz);
        return max;
    }

    private static List<Tier> buildTiers(List<Core> cores, boolean useCapacity) {
        List<Core> sorted = new ArrayList<>(cores);
        Collections.sort(sorted, (a, b) -> {
            int byMetric = Long.compare(b.metric(useCapacity), a.metric(useCapacity));
            if (byMetric != 0) return byMetric;
            return Integer.compare(b.index, a.index);
        });
        List<Tier> result = new ArrayList<>();
        for (Core core : sorted) {
            long metric = core.metric(useCapacity);
            Tier last = result.isEmpty() ? null : result.get(result.size() - 1);
            // 同一簇内的轻微频率差（如 2.76/2.8GHz）合并；不同性能层保留。
            if (last == null || metric < last.metric * 0.95) {
                last = new Tier(metric);
                result.add(last);
            }
            last.cores.add(core);
        }
        return result;
    }

    /**
     * 只从实读核心中选，返回数量最多 {@link #TARGET_CORES} 的列表。
     * 选择顺序最终会按核编号排序，避免 UI 和日志乱序。
     */
    private static List<Core> select(List<Core> all, List<Tier> tiers, boolean useCapacity) {
        if (all.isEmpty()) return new ArrayList<>();
        if (all.size() <= TARGET_CORES || tiers.size() <= 1) return new ArrayList<>(all);

        long maxMetric = tiers.get(0).metric;
        double littleRatio = useCapacity ? LITTLE_CAPACITY_RATIO : LITTLE_FREQ_RATIO;
        List<Tier> performance = new ArrayList<>();
        List<Tier> little = new ArrayList<>();
        for (Tier tier : tiers) {
            if (tier.metric < maxMetric * littleRatio) little.add(tier);
            else performance.add(tier);
        }

        Set<Integer> picked = new HashSet<>();
        List<Core> out = new ArrayList<>();
        if (!performance.isEmpty()) {
            if (!little.isEmpty() && performance.size() == 1) {
                // 只有一层性能核 + 小核：没有可区分的超大核，直接先挑这一层。
                addTier(out, picked, performance.get(0), TARGET_CORES);
            }
            else {
                // 有超大核层时最多取 2 个；大核/超大核补足到 4 个。
                addTier(out, picked, performance.get(0), Math.min(2, TARGET_CORES));
                for (int i = 1; i < performance.size() && out.size() < TARGET_CORES; i++) {
                    addTier(out, picked, performance.get(i), TARGET_CORES - out.size());
                }
            }
        }
        for (Tier tier : little) {
            if (out.size() >= TARGET_CORES) break;
            addTier(out, picked, tier, TARGET_CORES - out.size());
        }
        // 极端情况下（拓扑有缺口）再把所有还没选中的核心补齐，绝不硬编码编号。
        for (Tier tier : tiers) {
            if (out.size() >= TARGET_CORES) break;
            addTier(out, picked, tier, TARGET_CORES - out.size());
        }
        Collections.sort(out, (a, b) -> Integer.compare(a.index, b.index));
        return out;
    }

    private static void addTier(List<Core> out, Set<Integer> picked, Tier tier, int max) {
        int added = 0;
        for (Core core : tier.cores) {
            if (added >= max || out.size() >= TARGET_CORES) break;
            if (picked.add(core.index)) {
                out.add(core);
                added++;
            }
        }
    }

    private static long readLong(File file) {
        if (file == null || !file.isFile()) return 0;
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new FileReader(file));
            String line = reader.readLine();
            if (line == null) return 0;
            String trimmed = line.trim().toLowerCase(Locale.ENGLISH);
            return Long.parseLong(trimmed);
        }
        catch (Exception e) {
            return 0;
        }
        finally {
            if (reader != null) {
                try {
                    reader.close();
                }
                catch (Exception ignored) {
                }
            }
        }
    }
}
