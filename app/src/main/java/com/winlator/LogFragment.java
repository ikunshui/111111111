package com.winlator;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;

import com.winlator.deviceprofile.DeviceProfileFileLogger;
import com.winlator.widget.LogView;

import java.io.File;

/** Central switches for the three log systems. */
public class LogFragment extends Fragment {
    private static final String DEVICE_PREFS = "device_profile";

    private SharedPreferences appPreferences;
    private SharedPreferences devicePreferences;
    private TextView winlatorPath;
    private TextView devicePath;
    private TextView aiPath;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.log_fragment, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (getActivity() instanceof AppCompatActivity && ((AppCompatActivity)getActivity()).getSupportActionBar() != null) {
            ((AppCompatActivity)getActivity()).getSupportActionBar().setTitle(R.string.logs);
        }
        Context context = getContext();
        if (context == null) return;
        appPreferences = PreferenceManager.getDefaultSharedPreferences(context);
        devicePreferences = context.getSharedPreferences(DEVICE_PREFS, Context.MODE_PRIVATE);

        winlatorPath = view.findViewById(R.id.TVWinlatorLogPath);
        devicePath = view.findViewById(R.id.TVDeviceProfileLogPath);
        aiPath = view.findViewById(R.id.TVAiLogPath);

        CheckBox cbWinlator = view.findViewById(R.id.CBWinlatorLog);
        cbWinlator.setChecked(appPreferences.getBoolean("save_logs_to_file", false));
        cbWinlator.setOnCheckedChangeListener((buttonView, checked) -> {
            appPreferences.edit().putBoolean("save_logs_to_file", checked).apply();
            updatePaths(context);
        });

        CheckBox cbDevice = view.findViewById(R.id.CBDeviceProfileLog);
        cbDevice.setChecked(devicePreferences.getBoolean("diagnostic_log", true));
        DeviceProfileFileLogger.setEnabled(cbDevice.isChecked());
        cbDevice.setOnCheckedChangeListener((buttonView, checked) -> {
            devicePreferences.edit().putBoolean("diagnostic_log", checked).apply();
            DeviceProfileFileLogger.setEnabled(checked);
        });

        CheckBox cbAi = view.findViewById(R.id.CBAiLog);
        cbAi.setChecked(devicePreferences.getBoolean("ai_log_enabled", true));
        DeviceProfileFileLogger.setAiLogEnabled(cbAi.isChecked());
        cbAi.setOnCheckedChangeListener((buttonView, checked) -> {
            devicePreferences.edit().putBoolean("ai_log_enabled", checked).apply();
            DeviceProfileFileLogger.setAiLogEnabled(checked);
        });

        view.findViewById(R.id.BTLogDirRetry).setOnClickListener(v -> {
            DeviceProfileFileLogger.prepareStorage();
            updatePaths(context);
        });

        updatePaths(context);
    }

    private void updatePaths(Context context) {
        File winlatorLog = LogView.getLogFile();
        String custom = appPreferences.getString("log_file", null);
        String winlator = custom == null || custom.trim().isEmpty() ? winlatorLog.getPath() : custom;
        File dir = DeviceProfileFileLogger.currentDir();
        String logDir = dir != null ? dir.getPath() : DeviceProfileFileLogger.DIR_PRIMARY;
        winlatorPath.setText(getString(R.string.log_center_winlator_path, winlator));
        devicePath.setText(getString(R.string.log_center_device_path,
            logDir + "/device_profile_*.log"));
        aiPath.setText(getString(R.string.log_center_ai_path,
            logDir + "/device_profile_ai_chat_*.log"));

        TextView status = getView() == null ? null : getView().findViewById(R.id.TVLogDirStatus);
        if (status == null) return;
        if (DeviceProfileFileLogger.storageReady()) {
            status.setText(getString(R.string.log_center_dir_ready, logDir));
        }
        else {
            status.setText(getString(R.string.log_center_dir_pending,
                DeviceProfileFileLogger.DIR_PRIMARY, DeviceProfileFileLogger.spillCount()));
        }
    }
}
