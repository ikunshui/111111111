package com.winlator.ai;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Persists the last 10 diagnoses in app-private storage. */
public final class AiHistoryStore {
    private final File file;

    public AiHistoryStore(Context context) {
        this.file = new File(new File(context.getFilesDir(), "ai"), "history.json");
    }

    public List<AiDiagnosis> list() {
        ArrayList<AiDiagnosis> result = new ArrayList<>();
        if (!file.isFile()) return result;
        try {
            String json = new String(readAll(file), StandardCharsets.UTF_8);
            Object parsed = AiJson.parse(json);
            if (!(parsed instanceof List)) return result;
            for (Object item : (List<?>)parsed) {
                if (item instanceof Map) result.add(AiDiagnosis.fromMap((Map<?, ?>)item));
            }
        }
        catch (Exception ignored) {
        }
        AiHistory.trimToMax(result, AiHistory.MAX_ITEMS);
        return result;
    }

    public AiDiagnosis add(AiDiagnosis diagnosis) {
        if (diagnosis == null) return null;
        if (diagnosis.id == null || diagnosis.id.isEmpty()) diagnosis.id = UUID.randomUUID().toString();
        if (diagnosis.createdAt <= 0) diagnosis.createdAt = System.currentTimeMillis();
        List<AiDiagnosis> list = list();
        AiHistory.addNewestFirst(list, diagnosis, AiHistory.MAX_ITEMS);
        save(list);
        return diagnosis;
    }

    public void markApplied(String id, String backupId) {
        List<AiDiagnosis> list = list();
        for (AiDiagnosis item : list) {
            if (id != null && id.equals(item.id)) {
                item.applied = true;
                item.backupId = backupId == null ? "" : backupId;
                break;
            }
        }
        save(list);
    }

    public void markRolledBack(String id) {
        List<AiDiagnosis> list = list();
        for (AiDiagnosis item : list) {
            if (id != null && id.equals(item.id)) {
                item.applied = false;
                break;
            }
        }
        save(list);
    }

    private void save(List<AiDiagnosis> list) {
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) return;
            ArrayList<Object> root = new ArrayList<>();
            for (AiDiagnosis item : list) root.add(item.toMap());
            String json = AiJson.stringify(root);
            File temp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            if (file.exists()) file.delete();
            temp.renameTo(file);
        }
        catch (Exception ignored) {
        }
    }

    private static byte[] readAll(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int)file.length()];
            int offset = 0;
            while (offset < data.length) {
                int read = in.read(data, offset, data.length - offset);
                if (read < 0) break;
                offset += read;
            }
            return data;
        }
    }
}
