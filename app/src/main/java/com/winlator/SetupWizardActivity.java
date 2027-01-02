package com.winlator;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.winlator.core.UiSettings;

/** First-launch onboarding shown once to both fresh installs and upgrades. */
public final class SetupWizardActivity extends AppCompatActivity {
    private static final String PREFS = "setup_wizard";
    private static final String KEY_DONE = "done_v1";
    private static final int PAGE_COUNT = 3;

    private static final String URL_REPO = "https://github.com/ikunshui/111111111";
    private static final String URL_ORIGINAL = "https://github.com/brunodev85/winlator";
    private static final String URL_ISSUES = "https://github.com/ikunshui/111111111/issues";
    private static final String URL_DOUYIN = "https://v.douyin.com/9rY2MNK2Xdo/";
    private static final String EMAIL = "1547645453@qq.com";

    private ImageView iconView;
    private TextView titleView;
    private TextView bodyView;
    private RadioGroup themeGroup;
    private ScrollView supportScroll;
    private LinearLayout supportList;
    private Button backButton;
    private Button nextButton;
    private boolean bindingTheme;
    private int page;

    public static boolean shouldShow(Context context) {
        return !prefs(context).getBoolean(KEY_DONE, false);
    }

    public static void markDone(Context context) {
        prefs(context).edit().putBoolean(KEY_DONE, true).apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_setup_wizard);

        iconView = findViewById(R.id.IVSetupIcon);
        titleView = findViewById(R.id.TVSetupTitle);
        bodyView = findViewById(R.id.TVSetupBody);
        themeGroup = findViewById(R.id.RGSetupTheme);
        supportScroll = findViewById(R.id.SVSetupSupport);
        supportList = findViewById(R.id.LLSetupSupport);
        backButton = findViewById(R.id.BTSetupBack);
        nextButton = findViewById(R.id.BTSetupNext);

        bindThemeChoices();
        buildSupportRows();
        backButton.setOnClickListener((v) -> {
            if (page > 0) {
                page--;
                updatePage();
            }
        });
        nextButton.setOnClickListener((v) -> {
            if (page < PAGE_COUNT - 1) {
                page++;
                updatePage();
            }
            else {
                finishWizard();
            }
        });
        updatePage();
    }

    private void bindThemeChoices() {
        String mode = UiSettings.getThemeMode(this);
        bindingTheme = true;
        if (UiSettings.MODE_LIGHT.equals(mode)) {
            themeGroup.check(R.id.RBSetupThemeLight);
        }
        else if (UiSettings.MODE_DARK.equals(mode)) {
            themeGroup.check(R.id.RBSetupThemeDark);
        }
        else {
            themeGroup.check(R.id.RBSetupThemeSystem);
        }
        bindingTheme = false;
        themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            if (bindingTheme) return;
            if (checkedId == R.id.RBSetupThemeLight) {
                UiSettings.setThemeMode(this, UiSettings.MODE_LIGHT);
            }
            else if (checkedId == R.id.RBSetupThemeDark) {
                UiSettings.setThemeMode(this, UiSettings.MODE_DARK);
            }
            else {
                UiSettings.setThemeMode(this, UiSettings.MODE_SYSTEM);
            }
        });
    }

    private void buildSupportRows() {
        supportList.removeAllViews();
        addLinkRow(R.string.setup_wizard_repo_title, R.string.setup_wizard_repo_value, URL_REPO);
        addLinkRow(R.string.setup_wizard_original_title, R.string.setup_wizard_original_value, URL_ORIGINAL);
        addLinkRow(R.string.setup_wizard_issues_title, R.string.setup_wizard_issues_value, URL_ISSUES);
        addLinkRow(R.string.setup_wizard_douyin_title, R.string.setup_wizard_douyin_value, URL_DOUYIN);
        addEmailRow();
        addInfoRow(R.string.setup_wizard_version_title, versionName());
        addInfoRow(R.string.setup_wizard_privacy_title, getString(R.string.setup_wizard_privacy_body));
        addInfoRow(R.string.setup_wizard_ack_title, getString(R.string.setup_wizard_ack_body));
    }

    private void addLinkRow(int titleRes, int valueRes, String url) {
        addRow(getString(titleRes), getString(valueRes), true, (v) -> openUrl(url));
    }

    private void addEmailRow() {
        addRow(getString(R.string.setup_wizard_email_title),
            getString(R.string.setup_wizard_email_value), true, (v) -> openEmail());
    }

    private void addInfoRow(int titleRes, String value) {
        addRow(getString(titleRes), value, false, null);
    }

    private void addRow(String title, String value, boolean clickable, View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(10);
        row.setPadding(0, padding, 0, padding);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(getColor(R.color.onboarding_secondary_text));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleView.setLineSpacing(dp(2), 1f);
        row.addView(titleView);

        TextView valueView = new TextView(this);
        valueView.setText(value);
        valueView.setTextColor(getColor(clickable ? R.color.onboarding_accent : R.color.onboarding_text));
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        valueView.setLineSpacing(dp(2), 1f);
        valueView.setPadding(0, dp(4), 0, 0);
        row.addView(valueView);

        if (clickable) {
            TypedValue background = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true);
            row.setBackgroundResource(background.resourceId);
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(listener);
        }
        supportList.addView(row);
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        }
        catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.setup_wizard_open_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void openEmail() {
        try {
            startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + EMAIL)));
        }
        catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.setup_wizard_open_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private String versionName() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName == null ? "" : info.versionName;
        }
        catch (Exception e) {
            return "";
        }
    }

    private void updatePage() {
        supportScroll.setVisibility(page == 2 ? View.VISIBLE : View.GONE);
        themeGroup.setVisibility(page == 1 ? View.VISIBLE : View.GONE);
        if (page == 0) {
            iconView.setImageResource(R.drawable.ic_setup_cpu);
            titleView.setText(R.string.setup_wizard_cpu_title);
            bodyView.setText(R.string.setup_wizard_cpu_body);
        }
        else if (page == 1) {
            iconView.setImageResource(R.drawable.ic_setup_theme);
            titleView.setText(R.string.setup_wizard_theme_title);
            bodyView.setText(R.string.setup_wizard_theme_body);
        }
        else {
            iconView.setImageResource(R.drawable.ic_setup_heart);
            titleView.setText(R.string.setup_wizard_support_title);
            bodyView.setText(R.string.setup_wizard_support_body);
        }
        boolean canGoBack = page > 0;
        backButton.setEnabled(canGoBack);
        backButton.setAlpha(canGoBack ? 1f : 0.4f);
        nextButton.setText(page == PAGE_COUNT - 1
            ? R.string.setup_wizard_finish : R.string.setup_wizard_continue);
    }

    private void finishWizard() {
        markDone(this);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    @Override
    public void onBackPressed() {
        if (page > 0) {
            page--;
            updatePage();
        }
        else {
            super.onBackPressed();
        }
    }

    private int dp(int value) {
        return (int)(getResources().getDisplayMetrics().density * value + 0.5f);
    }
}
