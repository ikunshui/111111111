package com.winlator.deviceprofile;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;

import java.util.List;

/**
 * 保存前的"设备不兼容"拦截弹窗。
 *
 * 三个出口：
 * - 自动更改：调用方按建议回填界面（不直接落盘，用户能看到控件真的变了，再点一次保存）；
 * - 仍然保存：放行一次，由用户自己承担崩溃风险；
 * - 取消：什么都不做。
 */
public final class IncompatibilityDialog {

    public interface OnAutoFix {
        void onAutoFix();
    }

    private IncompatibilityDialog() {}

    public static void show(Context context, List<DeviceBlacklist.Issue> issues,
                            final OnAutoFix onAutoFix, final Runnable onSaveAnyway) {
        if (context == null || issues == null || issues.isEmpty()) return;

        AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle("部分设置与你的设备不兼容，启动就爆炸！");
        builder.setMessage(DeviceBlacklist.describe(issues));
        builder.setCancelable(false);

        builder.setPositiveButton("自动更改", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                if (onAutoFix != null) onAutoFix.onAutoFix();
            }
        });

        builder.setNeutralButton("仍然保存", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                dialog.dismiss();
                if (onSaveAnyway != null) onSaveAnyway.run();
            }
        });

        builder.setNegativeButton("取消", null);

        AlertDialog dialog = builder.create();
        dialog.show();
    }
}
