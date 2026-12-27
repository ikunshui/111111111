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
 * 固定优先级，唯一结果，不硬编码核心号：
 *
 * - ≤4 核：全核；
 * - 6/8 核：按实际频率/容量分簇，最高频簇先取，不足 4 个再从次高簇补，
 *   最高簇超过 4 个只取该簇最高的 4 个；
 * - 纯小核：按核编号取前 4 个，并返回低性能警告；
 * - 同构、读不到或检测失败：全核。
 *
 * 主频 / cpu_capacity 只用于拓扑分簇，不是 SoC 型号表。所有返回的核心编号都来自
 * 实际读到的核心列表，保证不会越界。native 与 WoW64 使用同一份列表（由调用方
 * 以 key=both 下发），这里不区分进程位数。
 */
public final class CpuTopology {

    public static final String SYSFS_CPU_ROOT = "/sys/devices/system/cpu";

    public static final int TARGET_CORES = 4;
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
    /** 至少有一个核心读不到主频时为 false：按检测失败处理，全核、不猜分簇。 */
    private final boolean reliable;

    private CpuTopology(List<Core> cores) {
        this.cores = Collections.unmodifiableList(new ArrayList<>(cores));
        boolean allCap = !cores.isEmpty();
        boolean allFreq = !cores.isEmpty();
        for (Core core : cores) if (core.capacity <= 0) { allCap = false; break; }
        for (Core core : cores) if (core.maxFreqKhz <= 0) { allFreq = false; break; }
        this.useCapacity = allCap;
        this.reliable = allFreq;
        this.tiers = buildTiers(this.cores, useCapacity);
        this.lowPerformance = this.reliable && maxFreqKhz(this.cores) <= LOW_PERF_MAX_KHZ;
        this.selected = Collections.unmodifiableList(select(this.cores, this.tiers,
            this.reliable, this.lowPerformance));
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
            // 目录存在但 cpufreq 读不到也要保留这个核心：这样“读不到主频”会走
            // reliable=false 的全核兜底，而不是把核心悄悄漏掉。
            if (!dir.isDirectory()) continue;
            long khz = readLong(new File(new File(dir, "cpufreq"), "cpuinfo_max_freq"));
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
            .append(" reliable=").append(reliable)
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
     * 固定优先级选择唯一列表。
     *
     * - ≤4 核：全核；
     * - 检测失败（任一主频缺失）：全核；
     * - 纯小核：按编号取前 4 个；
     * - 同构（只有一个簇）：全核；
     * - 6/8 核：从最高频簇开始按簇取，最多取 4 个；簇内先取编号靠后的核心，
     *   这样同一簇的编号选择稳定（本机 8 核得到 4,5,6,7）。
     */
    private static List<Core> select(List<Core> all, List<Tier> tiers,
                                     boolean reliable, boolean lowPerformance) {
        if (all.isEmpty()) return new ArrayList<>();
        if (all.size() <= TARGET_CORES) return new ArrayList<>(all);
        if (!reliable) return new ArrayList<>(all);
        if (lowPerformance) {
            List<Core> out = new ArrayList<>(all);
            Collections.sort(out, (a, b) -> Integer.compare(a.index, b.index));
            return new ArrayList<>(out.subList(0, Math.min(TARGET_CORES, out.size())));
        }
        if (tiers.size() <= 1) return new ArrayList<>(all);

        Set<Integer> picked = new HashSet<>();
        List<Core> out = new ArrayList<>();
        for (Tier tier : tiers) {
            if (out.size() >= TARGET_CORES) break;
            addTier(out, picked, tier, TARGET_CORES - out.size());
        }
        // 拓扑有缺口时补齐；仍然是实读核心，绝不写不存在的编号。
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
