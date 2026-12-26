package com.winlator.deviceprofile;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * CPU 拓扑：读 sysfs 的每核最大主频，把核心分成"大核 / 小核"。
 *
 * 不维护任何 SoC 型号表 —— 同一颗 SoC 在不同厂商手里频率和核数都能改，
 * 按实测主频分簇才是唯一对全设备通用的做法。
 *
 * 判定规则（刻意保守）：
 *   - 只读取得到的核才算数，读不到的核不猜；
 *   - 阈值 = 最高主频的 80%，低于它的算小核（768G：2.4GHz 大核 vs 1.8GHz 小核能分开）；
 *   - **全部核都过线时再按频率分组，把最低的一组踢出去**：麒麟 710A 这类
 *     2.0GHz(A73) / 1.7GHz(A53) 的 SoC，低频比是 0.85，光靠 80% 阈值会把 8 个核
 *     全判成大核，"只开大核"于是变成"全开"（MatePad SE 实测就是这个 bug）；
 *   - 大核少于 2 个就当拓扑不清晰，不输出亲和性建议（避免把单核设备锁死）；
 *   - 全部同频（单簇 SoC 与模拟器里常见）时分不出大小核，直接不输出建议。
 *
 * 纯 java.io，可离线自检。
 */
public final class CpuTopology {

    public static final String SYSFS_CPU_ROOT = "/sys/devices/system/cpu";

    /** 一个大核的编号与主频（KHz）。 */
    public static final class Core {
        public final int index;
        public final long maxFreqKhz;

        Core(int index, long maxFreqKhz) {
            this.index = index;
            this.maxFreqKhz = maxFreqKhz;
        }

        @Override
        public String toString() {
            return "cpu" + index + "@" + (maxFreqKhz / 1000) + "MHz";
        }
    }

    private final List<Core> cores;
    private final List<Core> bigCores;

    private CpuTopology(List<Core> cores) {
        this.cores = Collections.unmodifiableList(new ArrayList<>(cores));
        this.bigCores = Collections.unmodifiableList(selectBig(this.cores));
    }

    public static CpuTopology empty() {
        return new CpuTopology(new ArrayList<Core>());
    }

    /** 生产入口：读真实 sysfs，任何异常都退化为空拓扑。 */
    public static CpuTopology read() {
        return read(new File(SYSFS_CPU_ROOT), 64);
    }

    /** 测试入口：任意根目录 + 核数上限。 */
    public static CpuTopology read(File cpuRoot, int maxCores) {
        List<Core> found = new ArrayList<>();
        if (cpuRoot == null || !cpuRoot.isDirectory()) return empty();

        int limit = Math.max(1, Math.min(maxCores, 256));
        for (int i = 0; i < limit; i++) {
            File freq = new File(new File(new File(cpuRoot, "cpu" + i), "cpufreq"), "cpuinfo_max_freq");
            long khz = readLong(freq);
            if (khz > 0) found.add(new Core(i, khz));
        }
        return new CpuTopology(found);
    }

    /** 全部核心（按编号升序）。 */
    public List<Core> cores() {
        return cores;
    }

    public List<Core> bigCores() {
        return bigCores;
    }

    public int coreCount() {
        return cores.size();
    }

    public int bigCoreCount() {
        return bigCores.size();
    }

    public long maxFreqMhz() {
        long max = 0;
        for (Core core : cores) max = Math.max(max, core.maxFreqKhz);
        return max / 1000;
    }

    /** 大核编号，升序，逗号分隔；不足两个大核时返回空串。 */
    public String bigCoreCsv() {
        if (bigCores.size() < 2) return "";
        StringBuilder sb = new StringBuilder();
        for (Core core : bigCores) {
            if (sb.length() > 0) sb.append(',');
            sb.append(core.index);
        }
        return sb.toString();
    }

    /**
     * 至少 {@code minCount} 个高性能核的编号（按主频取最高的几个，输出按核编号升序）。
     *
     * 768G 这种 6 小 + 2 大核：只给 6,7 会让 D8VK/音频线程在双核上打架；
     * 这里放宽到 4,5,6,7（4 个最高频核）。分不出大小核时仍返回空串，避免在
     * 全同频 / 单簇 SoC 上胡乱锁核。
     */
    public String performanceCoreCsv(int minCount) {
        if (bigCores.size() < 2 || cores.isEmpty()) return "";
        int wanted = Math.max(Math.max(1, minCount), bigCores.size());
        if (wanted > cores.size()) wanted = cores.size();

        List<Core> sorted = new ArrayList<>(cores);
        Collections.sort(sorted, (a, b) -> {
            int byFreq = Long.compare(b.maxFreqKhz, a.maxFreqKhz);
            return byFreq != 0 ? byFreq : Integer.compare(b.index, a.index);
        });
        List<Core> selected = new ArrayList<>(sorted.subList(0, wanted));
        Collections.sort(selected, (a, b) -> Integer.compare(a.index, b.index));

        StringBuilder sb = new StringBuilder();
        for (Core core : selected) {
            if (sb.length() > 0) sb.append(',');
            sb.append(core.index);
        }
        return sb.toString();
    }

    /** 日志/UI 用的一行摘要。 */
    public String describe() {
        if (cores.isEmpty()) return "cpu topology: unavailable (sysfs not readable)";
        StringBuilder sb = new StringBuilder("cpu topology: cores=").append(cores.size())
            .append(" big=").append(bigCores.size())
            .append(" maxMhz=").append(maxFreqMhz())
            .append(" layout=[");
        for (int i = 0; i < cores.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(cores.get(i));
        }
        return sb.append(']').toString();
    }

    private static List<Core> selectBig(List<Core> cores) {
        List<Core> result = new ArrayList<>();
        if (cores.isEmpty()) return result;

        long max = 0;
        long min = Long.MAX_VALUE;
        for (Core core : cores) {
            max = Math.max(max, core.maxFreqKhz);
            min = Math.min(min, core.maxFreqKhz);
        }
        if (max <= 0) return result;
        // 全部同频：没有可区分的簇，硬分会把整个 CPU 锁成"就是全部核"，没有意义。
        if (max == min) return result;

        long threshold = (long)(max * 0.8);
        for (Core core : cores) {
            if (core.maxFreqKhz >= threshold) result.add(core);
        }

        // 全部核都过阈值 = 这颗 SoC 的低频核与高频核差得不够多（麒麟 710A：1.7GHz vs 2.0GHz，
        // 低频是高频的 85%），此时"过阈值"等于没判。退一步按频率分组，把最低的一组剔除，
        // 剩下的才是大核簇。5% 容差用来吃掉同簇内的频率微差（如 2.2/2.4GHz 同属大核）。
        if (result.size() == cores.size()) {
            long cutoff = (long)(min * 1.05);
            result.clear();
            for (Core core : cores) {
                if (core.maxFreqKhz > cutoff) result.add(core);
            }
        }

        // 分完还是"全部核"或"不够两个"，说明拓扑没法用，宁可不出建议。
        if (result.size() < 2 || result.size() == cores.size()) result.clear();
        return result;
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
