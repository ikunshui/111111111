package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 应用前快照。只保存传入的键值状态，不触碰容器二进制。 */
public final class BackupStore {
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
        return scope + "/" + dir.getName();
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
