package com.winlator.ai;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Backups and rollback for one container's .container file. Keeps the newest 10 backups. */
public final class AiBackupStore {
    public static final int MAX_BACKUPS = 10;
    private final File backupDir;
    private final File containerConfig;

    public AiBackupStore(File backupDir, File containerConfig) {
        this.backupDir = backupDir;
        this.containerConfig = containerConfig;
    }

    public List<File> listBackups() {
        ArrayList<File> result = new ArrayList<>();
        File[] files = backupDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile() && file.getName().matches("backup-[0-9]+(-[0-9]+)?\\.json")) {
                    result.add(file);
                }
            }
        }
        Collections.sort(result, Comparator.comparing(File::getName).reversed());
        return result;
    }

    public String backup(long nowMillis) throws IOException {
        if (!containerConfig.isFile()) throw new IOException("容器配置文件不存在");
        if (!backupDir.isDirectory() && !backupDir.mkdirs()) throw new IOException("无法创建备份目录");
        String name = "backup-" + nowMillis + ".json";
        int suffix = 1;
        while (new File(backupDir, name).exists()) {
            name = "backup-" + nowMillis + "-" + (suffix++) + ".json";
        }
        File target = new File(backupDir, name);
        File temp = new File(backupDir, name + ".tmp");
        copy(containerConfig, temp);
        if (!temp.renameTo(target)) {
            temp.delete();
            throw new IOException("无法保存备份");
        }
        prune();
        return name;
    }

    public boolean restore(String backupId) throws IOException {
        File backup = safeBackupFile(backupId);
        if (backup == null || !backup.isFile()) return false;
        File temp = new File(containerConfig.getParentFile(), containerConfig.getName() + ".rollback.tmp");
        copy(backup, temp);
        if (!temp.renameTo(containerConfig)) {
            temp.delete();
            throw new IOException("无法写回容器配置");
        }
        return true;
    }

    public File backupFile(String backupId) {
        try {
            return safeBackupFile(backupId);
        }
        catch (Exception e) {
            return null;
        }
    }

    public void prune() {
        List<File> files = listBackups();
        for (int i = MAX_BACKUPS; i < files.size(); i++) {
            File file = files.get(i);
            if (file.isFile()) file.delete();
        }
    }

    private File safeBackupFile(String backupId) throws IOException {
        if (backupId == null || !backupId.matches("backup-[0-9]+(-[0-9]+)?\\.json")) return null;
        File candidate = new File(backupDir, backupId);
        String base = backupDir.getCanonicalPath() + File.separator;
        if (!candidate.getCanonicalPath().startsWith(base)) return null;
        return candidate;
    }

    private static void copy(File source, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建目录");
        try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            out.flush();
        }
    }
}
