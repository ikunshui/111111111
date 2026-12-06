package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;

/**
 * 启动状态的持久化。刻意不用 SharedPreferences：
 *
 *  - apply() 是异步落盘，而这里要记的恰恰是"进程会突然死"，异步写可能正好丢掉；
 *  - commit() 虽同步，但会整体重写 XML，启动路径上成本更高；
 *  - 崩溃标记必须在启动 wine 之前真正落到磁盘，所以这里手写 temp + fsync + rename。
 *
 * 纯 java.io，可离线自检。
 */
public final class RunStateStore {
    private static final String FILE_PREFIX = "run_";
    private static final String FILE_SUFFIX = ".state";

    private final File dir;

    public RunStateStore(File dir) {
        this.dir = dir;
    }

    public File dir() {
        return dir;
    }

    /** scope 到文件名的映射：保留可读前缀，后缀用哈希保证不同 scope 不碰撞。 */
    public File fileFor(String scope) {
        String safe = scope == null ? "" : scope;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < safe.length() && sb.length() < 48; i++) {
            char c = safe.charAt(i);
            sb.append(Character.isLetterOrDigit(c) || c == '-' || c == '_' ? c : '_');
        }
        if (sb.length() == 0) sb.append("default");
        String hash = Integer.toHexString(safe.hashCode()).toLowerCase(Locale.ENGLISH);
        return new File(dir, FILE_PREFIX + sb + "_" + hash + FILE_SUFFIX);
    }

    /** 读不到或内容损坏都返回 null：宁可当作"没有状态"，也不要误判崩溃。 */
    public RunState read(String scope) {
        File file = fileFor(scope);
        if (!file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            return RunState.parse(RuleSet.readAll(in));
        }
        catch (IOException e) {
            DeviceProfileFileLogger.warn(DeviceProfileFileLogger.STATE, "run_state: read failed, treating as no state: " + file.getPath());
            return null;
        }
    }

    /**
     * 写状态并 fsync 后才返回。rename 前失败会清掉临时文件，
     * 保证不会留下半截内容被当成有效状态读出来。
     */
    public boolean write(RunState state) throws IOException {
        if (state == null) throw new IllegalArgumentException("state is required");
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("cannot create run_state dir: " + dir.getPath());
        }
        File target = fileFor(state.scope());
        File temp = new File(dir, target.getName() + ".tmp");
        byte[] bytes = state.serialize().getBytes("UTF-8");

        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException("rename failed: " + temp.getPath() + " -> " + target.getPath());
        }
        return true;
    }

    public void delete(String scope) {
        File file = fileFor(scope);
        if (file.isFile()) file.delete();
    }

    /** 测试与诊断用：把某次状态文件原文读出来（不做解析）。 */
    public String readRaw(String scope) throws IOException {
        File file = fileFor(scope);
        if (!file.isFile()) return "";
        try (InputStream in = new FileInputStream(file)) {
            return RuleSet.readAll(in);
        }
    }
}
