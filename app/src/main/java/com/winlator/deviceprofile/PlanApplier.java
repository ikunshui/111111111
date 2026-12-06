package com.winlator.deviceprofile;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 唯一允许写盘的对象。约定：先备份、再预览、再写、再审计、再回读校验。
 * 任何一步失败都中止，不继续写。
 */
public interface PlanApplier {

    interface EnvWriter {
        Map<String, String> read();
        void write(Map<String, String> next) throws IOException;
    }

    final class Result {
        public enum Status { APPLIED, REJECTED, FAILED }

        public final Status status;
        public final String backupId;
        public final boolean verified;
        public final String message;

        Result(Status status, String backupId, boolean verified, String message) {
            this.status = status;
            this.backupId = backupId == null ? "" : backupId;
            this.verified = verified;
            this.message = message == null ? "" : message;
        }

        @Override
        public String toString() {
            return status + " backup=" + backupId + " verified=" + verified + " " + message;
        }
    }

    Preview dryRun(OptimizationPlan plan, Map<String, String> currentEnv);

    Result apply(EnvWriter writer, String scope, OptimizationPlan plan, boolean userConfirmed);

    Result rollback(EnvWriter writer, String scope, String backupId);

    List<String> listBackups(String scope);

    final class Default implements PlanApplier {
        private final BackupStore backups;
        private final AuditLog audit;

        public Default(File backupRoot, File auditDir) {
            this.backups = new BackupStore(backupRoot);
            this.audit = new AuditLog(auditDir);
        }

        @Override
        public Preview dryRun(OptimizationPlan plan, Map<String, String> currentEnv) {
            Preview preview = new Preview();
            Map<String, String> working = new LinkedHashMap<>(currentEnv);
            for (Action action : plan.actions()) {
                String before = working.containsKey(action.key()) ? working.get(action.key()) : "";
                applyOne(working, action);
                String after = working.containsKey(action.key()) ? working.get(action.key()) : "";
                // 非 env 动作（CPU 亲和性、容器默认值、rc 覆盖）也要在预览里能认出来，
                // 统一写成 "env" 会让人以为它写进了环境变量。
                String scopeLabel = action.isEnv()
                    ? "env" : action.kind().name().toLowerCase(java.util.Locale.ENGLISH);
                preview.add(new Preview.DiffLine(scopeLabel, action.key(), before, after, ""));
            }
            for (OptimizationPlan.Conflict conflict : plan.conflicts()) {
                preview.block("conflict on " + conflict.key() + ": " + conflict.reason());
            }
            for (String skipped : plan.skipped()) preview.block(skipped);
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "dry-run: actions="+plan.actions().size()
                +" changes="+preview.lines().size()+" blocked="+preview.blocked().size()
                +" detail="+preview.toPrintable().replace("\n", " ; "));
            return preview;
        }

        @Override
        public Result apply(EnvWriter writer, String scope, OptimizationPlan plan, boolean userConfirmed) {
            if (!userConfirmed) return new Result(Result.Status.REJECTED, "", false, "user confirmation required");
            if (plan.hasConflicts()) return new Result(Result.Status.REJECTED, "", false, "unresolved conflicts");

            Map<String, String> before = new LinkedHashMap<>(writer.read());
            String backupId;
            try {
                backupId = backups.backup(scope, before);
            }
            catch (IOException e) {
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH, "apply failed at backup stage: scope="+scope, e);
                return new Result(Result.Status.FAILED, "", false, "backup failed: " + e.getMessage());
            }
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "apply: scope="+scope+" backup="+backupId
                +" planned=["+plan.actionsJoined()+"]");

            Map<String, String> next = new LinkedHashMap<>(before);
            for (Action action : plan.actions()) applyOne(next, action);

            try {
                writer.write(next);
            }
            catch (IOException e) {
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH, "apply failed at write stage: scope="+scope+" backup="+backupId, e);
                return new Result(Result.Status.FAILED, backupId, false, "write failed: " + e.getMessage());
            }

            boolean auditOk = true;
            for (Map.Entry<String, String> entry : next.entrySet()) {
                String key = entry.getKey();
                String oldValue = before.containsKey(key) ? before.get(key) : "";
                if (oldValue.equals(entry.getValue())) continue;
                try {
                    audit.record("auto", scope, "", key, oldValue, entry.getValue(), "applied", backupId);
                }
                catch (IOException e) {
                    auditOk = false;
                }
            }

            Map<String, String> verify = writer.read();
            boolean verified = verify.equals(next);
            StringBuilder changed = new StringBuilder();
            for (Map.Entry<String, String> entry : next.entrySet()) {
                String key = entry.getKey();
                String oldValue = before.containsKey(key) ? before.get(key) : "";
                if (oldValue.equals(entry.getValue())) continue;
                if (changed.length() > 0) changed.append(" | ");
                changed.append(key).append(": ").append(oldValue).append(" -> ").append(entry.getValue());
            }
            // verified 只证明 env 写入被回读确认；BOX64_OVERRIDE 走 rc 文件、组件/容器默认值
            // 走别的通路，这里必须把校验范围写进日志，否则 verified=true 会被误读成"全部生效"。
            String verifyScope = plan.hasNonEnvActions() ? "envOnly" : "full";
            DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "apply result: scope="+scope+" status=APPLIED backup="+backupId
                +" verified="+verified+" verifyScope="+verifyScope+" auditOk="+auditOk+" changed=["+changed+"]");
            return new Result(Result.Status.APPLIED, backupId, verified,
                auditOk ? "" : "auditIncomplete");
        }

        @Override
        public Result rollback(EnvWriter writer, String scope, String backupId) {
            try {
                Map<String, String> snapshot = backups.restore(backupId);
                writer.write(snapshot);
                audit.record("user", scope, "", "*", "", "", "rollback", backupId);
                DeviceProfileFileLogger.info(DeviceProfileFileLogger.LAUNCH, "rollback: scope="+scope+" backup="+backupId+" status=APPLIED");
                return new Result(Result.Status.APPLIED, backupId, true, "rolled back");
            }
            catch (IOException e) {
                DeviceProfileFileLogger.error(DeviceProfileFileLogger.LAUNCH, "rollback failed: scope="+scope+" backup="+backupId, e);
                return new Result(Result.Status.FAILED, backupId, false, "rollback failed: " + e.getMessage());
            }
        }

        @Override
        public List<String> listBackups(String scope) {
            List<String> result = new ArrayList<>();
            File[] files = new File(backups.rootDir(), scope).listFiles();
            if (files == null) return result;
            for (File file : files) if (file.isDirectory()) result.add(scope + "/" + file.getName());
            return result;
        }

        private static void applyOne(Map<String, String> env, Action action) {
            switch (action.kind()) {
                case ENV_SET:
                    env.put(action.key(), action.value());
                    break;
                case ENV_APPEND: {
                    String existing = env.get(action.key());
                    if (existing == null || existing.isEmpty()) env.put(action.key(), action.value());
                    else if (!containsToken(existing, action.value())) env.put(action.key(), existing + "," + action.value());
                    break;
                }
                case ENV_UNSET:
                    env.remove(action.key());
                    break;
                default:
                    break;
            }
        }

        private static boolean containsToken(String csv, String token) {
            for (String part : csv.split(",")) if (part.trim().equalsIgnoreCase(token)) return true;
            return false;
        }
    }
}
