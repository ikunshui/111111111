package com.winlator.deviceprofile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 追加式审计日志，按月分文件，永不覆盖。 */
public final class AuditLog {
    private final File dir;

    public AuditLog(File dir) {
        this.dir = dir;
    }

    public void record(String actor, String scope, String ruleId, String key,
                       String before, String after, String result, String backupId) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create audit dir: " + dir);
        String month = new SimpleDateFormat("yyyyMM", Locale.ENGLISH).format(new Date());
        String ts = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ENGLISH).format(new Date());
        File file = new File(dir, month + ".log");
        String line = "{\"ts\":\"" + ts + "\",\"actor\":\"" + n(actor) + "\",\"scope\":\"" + n(scope)
            + "\",\"rule\":\"" + n(ruleId) + "\",\"key\":\"" + n(key) + "\",\"before\":\"" + n(before)
            + "\",\"after\":\"" + n(after) + "\",\"result\":\"" + n(result)
            + "\",\"backup\":\"" + n(backupId) + "\"}\n";
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(line.getBytes("UTF-8"));
        }
    }

    public File dir() { return dir; }

    private static String n(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
