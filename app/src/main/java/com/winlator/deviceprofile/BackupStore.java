package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 应用前快照。只保存传入的键值状态，不触碰容器二进制。
 * 每个 scope 只保留最近 {@link #DEFAULT_KEEP} 份，避免"每次启动一份备份"无限增长。
 */
public final class BackupStore {
    /** 每个 scope 保留的份数。启动路径每次都会备份，所以必须有上限。 */
    public static final int DEFAULT_KEEP = 10;

    private final File rootDir;

    public BackupStore(File rootDir) {
        this.rootDir = rootDir;
    }

    public File rootDir() { return rootDir; }

    public String backup(String scope, Map<String, String> snapshot) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ENGLISH).format(new Date());
        File dir = new File(new File(rootDir, scope), stamp);
        int suffix = 1;
        while (dir.exists()) {
            dir = new File(new File(rootDir, scope), stamp + "-" + (suffix++));
        }
        if (!dir.mkdirs()) throw new IOException("cannot create backup dir: " + dir);
        File target = new File(dir, "snapshot.json");
        try (FileOutputStream out = new FileOutputStream(target)) {
            out.write(toJson(snapshot).getBytes("UTF-8"));
        }
        String id = scope + "/" + dir.getName();
        prune(scope, DEFAULT_KEEP);
        return id;
    }

    /** 按目录名倒序保留最近 keep 份，返回被清理掉的备份 id。 */
    public List<String> prune(String scope, int keep) {
        List<String> removed = new ArrayList<>();
        File scopeDir = new File(rootDir, scope);
        File[] entries = scopeDir.listFiles();
        if (entries == null) return removed;

        List<File> dirs = new ArrayList<>();
        for (File entry : entries) if (entry.isDirectory()) dirs.add(entry);
        if (dirs.size() <= keep) return removed;

        Collections.sort(dirs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                // 目录名是 yyyyMMdd-HHmmss[-n]，字典序即时间序，倒序保留最新
                return b.getName().compareTo(a.getName());
            }
        });
        for (int i = keep; i < dirs.size(); i++) {
            File dir = dirs.get(i);
            if (deleteRecursive(dir)) removed.add(scope + "/" + dir.getName());
        }
        if (!removed.isEmpty()) {
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "backup prune: scope="+scope+" keep="+keep
                +" removed=["+OptimizationPlan.join(removed)+"]");
        }
        return removed;
    }

    private static boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursive(child);
        }
        return file.delete();
    }

    @SuppressWarnings("unchecked")
    public Map<String, String> restore(String backupId) throws IOException {
        File file = new File(new File(rootDir, backupId), "snapshot.json");
        if (!file.isFile()) throw new IOException("backup not found: " + backupId);
        String json;
        try (InputStream in = new FileInputStream(file)) {
            json = RuleSet.readAll(in);
        }
        Object parsed = RuleSet.JsonParser.parse(json);
        if (!(parsed instanceof Map)) throw new IOException("corrupt backup: " + backupId);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : ((Map<String, Object>) parsed).entrySet()) {
            result.put(entry.getKey(), entry.getValue() == null ? "" : String.valueOf(entry.getValue()));
        }
        return result;
    }

    public static String toJson(Map<String, String> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(escape(entry.getKey())).append("\":\"").append(escape(entry.getValue())).append('"');
        }
        return sb.append('}').toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
