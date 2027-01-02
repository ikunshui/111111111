package com.winlator.contentdialog;

import android.content.Context;
import android.util.Log;
import android.view.View;
import android.widget.CheckBox;
import android.widget.Spinner;

import com.winlator.R;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.AppUtils;
import com.winlator.core.DefaultVersion;
import com.winlator.core.EnvVars;
import com.winlator.core.GPUHelper;
import com.winlator.core.GeneralComponents;
import com.winlator.core.KeyValueSet;
import com.winlator.core.StringUtils;
import com.winlator.deviceprofile.DeviceProfileService;
import com.winlator.deviceprofile.DeviceFingerprint;
import com.winlator.deviceprofile.OptimizationPlan;
import com.winlator.deviceprofile.PlanApplier;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turnip 配置对话框。设备相关的 TU_DEBUG 决策全部委托给 com.winlator.deviceprofile 规则表，
 * 本类不再包含任何按型号分支的硬编码逻辑。
 */
public class TurnipConfigDialog extends ContentDialog {
    private static final GPUHelper.VkPresentMode DEFAULT_PRESENT_MODE = GPUHelper.VkPresentMode.MAILBOX;
    private static final String TAG = "DeviceProfile";

    public TurnipConfigDialog(final View anchor) {
        super(anchor.getContext(), R.layout.turnip_config_dialog);
        setIcon(R.drawable.ic_m3_display_settings);
        Context context = anchor.getContext();
        setTitle("Turnip "+context.getString(R.string.configuration));

        final Spinner sVersion = findViewById(R.id.SVersion);
        final Spinner sMaxDeviceMemory = findViewById(R.id.SMaxDeviceMemory);
        final CheckBox cbDirectRendering = findViewById(R.id.CBDirectRendering);
        final Spinner sPresentMode = findViewById(R.id.SPresentMode);

        KeyValueSet config = new KeyValueSet(anchor.getTag());
        cbDirectRendering.setChecked(config.getBoolean("directRendering", true));
        AppUtils.setSpinnerSelectionFromMemorySize(sMaxDeviceMemory, config.get("maxDeviceMemory", "0"));
        sPresentMode.setSelection(config.getInt("presentMode", DEFAULT_PRESENT_MODE.ordinal()), false);

        final String version = config.get("version");
        GeneralComponents.initViews(GeneralComponents.Type.TURNIP, findViewById(R.id.TurnipToolbox), sVersion, version, DefaultVersion.TURNIP);

        setOnConfirmCallback(() -> {
            KeyValueSet newConfig = new KeyValueSet();
            newConfig.put("version", StringUtils.parseNumber(sVersion.getSelectedItem()));
            newConfig.put("maxDeviceMemory", StringUtils.parseMemorySize(sMaxDeviceMemory.getSelectedItem()));
            newConfig.put("directRendering", cbDirectRendering.isChecked() ? "1" : "0");
            newConfig.put("presentMode", sPresentMode.getSelectedItemPosition());
            anchor.setTag(newConfig.toString());
        });
    }

    /**
     * 启动路径调用：先写固定项，再由规则表追加设备相关项。
     * 规则表不可用时宁可什么都不加，也不回退到按型号猜测。
     */
    public static void setEnvVars(Context context, KeyValueSet config, EnvVars envVars) {
        String maxDeviceMemory = config.get("maxDeviceMemory", "0");
        if (!maxDeviceMemory.equals("0")) envVars.put("TU_OVERRIDE_HEAP_SIZE", maxDeviceMemory);
        if (config.getBoolean("directRendering", true)) envVars.put("MESA_VK_WSI_NATIVE_MEM_IMPORTED", "1");

        int presentModeIdx = config.getInt("presentMode", DEFAULT_PRESENT_MODE.ordinal());
        String presentMode = GPUHelper.VkPresentMode.values()[presentModeIdx].value();
        envVars.put("MESA_VK_WSI_PRESENT_MODE", presentMode);

        applyDeviceRules(context, envVars);
    }

    private static void applyDeviceRules(Context context, EnvVars envVars) {
        if (!DeviceProfileService.isRuleSetAvailable(context)) {
            Log.w(TAG, "Turnip: rule set unavailable, TU_DEBUG keeps the caller value");
            return;
        }
        try {
            Map<String, String> runtimeFacts = new HashMap<>();
            runtimeFacts.put(DeviceFingerprint.PRIMARY_DRIVER, GraphicsDrivers.TURNIP);

            OptimizationPlan plan = DeviceProfileService.resolve(context, runtimeFacts, "turnip");
            if (plan.actions().isEmpty()) return;

            File base = new File(context.getFilesDir(), "deviceprofile");
            PlanApplier applier = new PlanApplier.Default(new File(base, "backups"), new File(base, "audit"));
            PlanApplier.Result result = applier.apply(envVarsWriter(envVars), "launch", plan, true);
            if (result.status != PlanApplier.Result.Status.APPLIED) {
                Log.w(TAG, "Turnip: apply not applied ("+result.status+"), env left as caller value");
            }
        }
        catch (Exception e) {
            Log.w(TAG, "Turnip: device rules skipped, keeping TU_DEBUG as-is", e);
        }
    }

    /** EnvVars 与 PlanApplier 的读写视图。 */
    private static PlanApplier.EnvWriter envVarsWriter(final EnvVars envVars) {
        return new PlanApplier.EnvWriter() {
            @Override
            public Map<String, String> read() {
                Map<String, String> map = new LinkedHashMap<>();
                for (String key : envVars) map.put(key, envVars.get(key));
                return map;
            }

            @Override
            public void write(Map<String, String> next) {
                envVars.clear();
                for (Map.Entry<String, String> entry : next.entrySet()) envVars.put(entry.getKey(), entry.getValue());
            }
        };
    }

    private static boolean containsToken(String csv, String token) {
        for (String part : csv.split(",")) if (part.trim().equalsIgnoreCase(token)) return true;
        return false;
    }

}
