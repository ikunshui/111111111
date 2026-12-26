package com.winlator.alsaserver;

/**
 * ALSA 并发客户端计数器（纯 Java，便于自检）。
 *
 * Wine 的老游戏会在短时间内反复打开/关闭大量 ALSA 客户端。服务端原来对连接数没有上限，
 * 每个连接又各自有一个轮询线程；连接回收一旦出问题，线程和 fd 会越堆越多。
 * 这里给并发活跃客户端设一个硬上限，并记录峰值/拒绝次数，启动日志可以看到。
 */
public final class ALSAConnectionLimiter {
    /** 64 个并发 ALSA 客户端：足够覆盖游戏的多路音频，同时把线程数封顶。 */
    public static final int DEFAULT_MAX_CLIENTS = 64;
    /** native 层再留 8 个余量；正常拒绝由 Java 层记录，极端风暴才不会挂死 accept 线程。 */
    public static final int NATIVE_HARD_CAP = DEFAULT_MAX_CLIENTS + 8;

    private final int maxClients;
    private int active;
    private int peak;
    private int total;
    private int rejected;

    public ALSAConnectionLimiter() {
        this(DEFAULT_MAX_CLIENTS);
    }

    public ALSAConnectionLimiter(int maxClients) {
        this.maxClients = Math.max(1, maxClients);
    }

    public synchronized boolean acquire() {
        total++;
        if (active >= maxClients) {
            rejected++;
            return false;
        }
        active++;
        if (active > peak) peak = active;
        return true;
    }

    public synchronized void release() {
        if (active > 0) active--;
    }

    public synchronized int active() {
        return active;
    }

    public synchronized int peak() {
        return peak;
    }

    public synchronized int total() {
        return total;
    }

    public synchronized int rejected() {
        return rejected;
    }

    public int maxClients() {
        return maxClients;
    }

    public synchronized String stats() {
        return "active=" + active + "/" + maxClients + " peak=" + peak
            + " total=" + total + " rejected=" + rejected;
    }
}
