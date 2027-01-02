package com.winlator;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.winlator.core.UiSettings;

/**
 * UI-only appearance page: theme mode (system / light / dark) and Material You dynamic color.
 * Everything here only writes the ui_theme_mode / ui_dynamic_color preferences.
 */
public class AppearanceFragment extends Fragment {
    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.appearance_fragment, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        AppCompatActivity activity = (AppCompatActivity)getActivity();
        if (activity != null && activity.getSupportActionBar() != null) {
            activity.getSupportActionBar().setTitle(R.string.appearance);
        }

        final Context context = requireContext();
        MaterialRadioButton rbSystem = view.findViewById(R.id.RBThemeSystem);
        MaterialRadioButton rbLight = view.findViewById(R.id.RBThemeLight);
        MaterialRadioButton rbDark = view.findViewById(R.id.RBThemeDark);

        String mode = UiSettings.getThemeMode(context);
        rbSystem.setChecked(UiSettings.MODE_SYSTEM.equals(mode));
        rbLight.setChecked(UiSettings.MODE_LIGHT.equals(mode));
        rbDark.setChecked(UiSettings.MODE_DARK.equals(mode));

        view.findViewById(R.id.RowThemeSystem).setOnClickListener((v) -> selectTheme(UiSettings.MODE_SYSTEM));
        view.findViewById(R.id.RowThemeLight).setOnClickListener((v) -> selectTheme(UiSettings.MODE_LIGHT));
        view.findViewById(R.id.RowThemeDark).setOnClickListener((v) -> selectTheme(UiSettings.MODE_DARK));

        final MaterialSwitch dynamicSwitch = view.findViewById(R.id.SWDynamicColor);
        View dynamicRow = view.findViewById(R.id.RowDynamicColor);
        android.widget.TextView dynamicHint = view.findViewById(R.id.TVDynamicColorHint);

        boolean supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
        if (!supported) {
            dynamicSwitch.setChecked(false);
            dynamicSwitch.setEnabled(false);
            dynamicRow.setClickable(false);
            dynamicRow.setFocusable(false);
            dynamicHint.setText(R.string.appearance_dynamic_color_unsupported);
        }
        else {
            dynamicSwitch.setChecked(UiSettings.isDynamicColorEnabled(context));
            dynamicSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (UiSettings.isDynamicColorEnabled(context) == isChecked) return;
                UiSettings.setDynamicColorEnabled(context, isChecked);
                recreateOnAppearance();
            });
            dynamicRow.setClickable(true);
            dynamicRow.setFocusable(true);
            dynamicRow.setOnClickListener((v) -> dynamicSwitch.toggle());
        }
    }

    private void recreateOnAppearance() {
        if (getActivity() == null) return;
        Intent intent = getActivity().getIntent();
        intent.putExtra("selected_menu_item_id", R.id.menu_item_appearance);
        getActivity().recreate();
    }

    private void selectTheme(String mode) {
        if (mode.equals(UiSettings.getThemeMode(requireContext()))) return;
        UiSettings.setThemeMode(requireContext(), mode);
        recreateOnAppearance();
    }
}
