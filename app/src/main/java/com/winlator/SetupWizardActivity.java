package com.winlator;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.interpolator.view.animation.FastOutSlowInInterpolator;

import com.winlator.core.UiSettings;

/** First-launch onboarding shown once to both fresh installs and upgrades. */
public final class SetupWizardActivity extends AppCompatActivity {
    private static final String PREFS = "setup_wizard";
    private static final String KEY_DONE = "done_v1";
    private static final int PAGE_WELCOME = 0;
    private static final int PAGE_AI = 1;
    private static final int PAGE_CPU = 2;
    private static final int PAGE_THEME = 3;
    private static final int PAGE_SUPPORT = 4;
    private static final int PAGE_COUNT = 5;

    private static final String URL_REPO = "https://github.com/ikunshui/111111111";
    private static final String URL_ORIGINAL = "https://github.com/brunodev85/winlator";
    private static final String URL_ISSUES = "https://github.com/ikunshui/111111111/issues";
    private static final String URL_DOUYIN = "https://v.douyin.com/9rY2MNK2Xdo/";
    private static final String EMAIL = "1547645453@qq.com";

    private final View[] pages = new View[PAGE_COUNT];
    private FrameLayout pagesHost;
    private RadioGroup themeGroup;
    private LinearLayout supportList;
    private boolean bindingTheme;
    private boolean animating;
    private int page = PAGE_WELCOME;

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
        pagesHost = findViewById(R.id.FLSetupPages);
        buildPages();
        pages[page].setVisibility(View.VISIBLE);
    }

    private void buildPages() {
        for (int i = 0; i < PAGE_COUNT; i++) {
            View pageView = getLayoutInflater().inflate(R.layout.view_setup_page, pagesHost, false);
            pageView.setVisibility(View.GONE);
            pagesHost.addView(pageView);
            pages[i] = pageView;
        }

        configureWelcomePage(pages[PAGE_WELCOME]);
        configureAiPage(pages[PAGE_AI]);
        configureCpuPage(pages[PAGE_CPU]);
        configureThemePage(pages[PAGE_THEME]);
        configureSupportPage(pages[PAGE_SUPPORT]);
    }

    private void configureWelcomePage(View pageView) {
        setHeader(pageView, R.mipmap.ic_launcher, R.string.setup_wizard_welcome_title,
            R.string.setup_wizard_welcome_body, true, false, true);
        Button back = pageView.findViewById(R.id.BTSetupBack);
        Button next = pageView.findViewById(R.id.BTSetupNext);
        back.setVisibility(View.GONE);
        next.setText(R.string.setup_wizard_welcome_button);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)next.getLayoutParams();
        params.setMarginStart(0);
        next.setLayoutParams(params);
        next.setBackgroundTintList(ColorStateList.valueOf(getColor(R.color.onboarding_deep_blue)));
        next.setOnClickListener((v) -> showPage(PAGE_AI, true));
    }

    private void configureAiPage(View pageView) {
        setHeader(pageView, R.drawable.ic_m3_ai, R.string.setup_wizard_ai_title,
            R.string.setup_wizard_ai_body, false, true, false);
        FrameLayout content = pageView.findViewById(R.id.FLSetupContent);
        getLayoutInflater().inflate(R.layout.view_setup_ai_content, content, true);
        wireNavigation(pageView, PAGE_AI);
    }

    private void configureCpuPage(View pageView) {
        setHeader(pageView, R.drawable.ic_setup_cpu, R.string.setup_wizard_cpu_title,
            R.string.setup_wizard_cpu_body, false, true, false);
        wireNavigation(pageView, PAGE_CPU);
    }

    private void configureThemePage(View pageView) {
        setHeader(pageView, R.drawable.ic_setup_theme, R.string.setup_wizard_theme_title,
            R.string.setup_wizard_theme_body, false, true, false);
        FrameLayout content = pageView.findViewById(R.id.FLSetupContent);
        getLayoutInflater().inflate(R.layout.view_setup_theme_content, content, true);
        themeGroup = pageView.findViewById(R.id.RGSetupTheme);
        bindThemeChoices();
        wireNavigation(pageView, PAGE_THEME);
    }

    private void configureSupportPage(View pageView) {
        setHeader(pageView, R.drawable.ic_setup_heart, R.string.setup_wizard_support_title,
            R.string.setup_wizard_support_body, false, true, false);
        FrameLayout content = pageView.findViewById(R.id.FLSetupContent);
        getLayoutInflater().inflate(R.layout.view_setup_support_content, content, true);
        supportList = pageView.findViewById(R.id.LLSetupSupport);
        buildSupportRows();
        wireNavigation(pageView, PAGE_SUPPORT);
    }

    private void wireNavigation(View pageView, int pageIndex) {
        Button back = pageView.findViewById(R.id.BTSetupBack);
        Button next = pageView.findViewById(R.id.BTSetupNext);
        back.setOnClickListener((v) -> {
            if (!animating && pageIndex > 0) showPage(pageIndex - 1, false);
        });
        next.setText(pageIndex == PAGE_SUPPORT
            ? R.string.setup_wizard_finish : R.string.setup_wizard_continue);
        next.setOnClickListener((v) -> {
            if (animating || pageIndex != page) return;
            if (pageIndex == PAGE_SUPPORT) {
                finishWizard();
            }
            else {
                showPage(pageIndex + 1, true);
            }
        });
    }

    private void setHeader(View pageView, int iconRes, int titleRes, int bodyRes,
                           boolean iconOnLeft, boolean tintIcon, boolean appIcon) {
        LinearLayout iconRow = pageView.findViewById(R.id.LLSetupIconRow);
        iconRow.setGravity(iconOnLeft ? Gravity.START : Gravity.END);
        ImageView icon = pageView.findViewById(R.id.IVSetupIcon);
        icon.setImageResource(iconRes);
        if (tintIcon) {
            icon.setImageTintList(ColorStateList.valueOf(getColor(R.color.onboarding_accent)));
        }
        else {
            icon.setImageTintList(null);
        }
        int size = appIcon ? dp(62) : dp(46);
        ViewGroup.LayoutParams params = icon.getLayoutParams();
        params.width = size;
        params.height = size;
        icon.setLayoutParams(params);
        ((TextView)pageView.findViewById(R.id.TVSetupTitle)).setText(titleRes);
        ((TextView)pageView.findViewById(R.id.TVSetupBody)).setText(bodyRes);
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
        int padding = dp(12);
        row.setPadding(0, padding, 0, padding);

        TextView titleView = new TextView(this);
        titleView.setText(title);
        titleView.setTextColor(getColor(R.color.onboarding_secondary_text));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        titleView.setLineSpacing(dp(2), 1f);
        row.addView(titleView);

        TextView valueView = new TextView(this);
        valueView.setText(value);
        valueView.setTextColor(getColor(clickable ? R.color.onboarding_accent : R.color.onboarding_text));
        valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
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

    private void showPage(int target, boolean forward) {
        if (animating || target < 0 || target >= PAGE_COUNT || target == page) return;
        animating = true;
        final View current = pages[page];
        final View next = pages[target];
        int width = pagesHost.getWidth();
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        if (forward) {
            next.setVisibility(View.VISIBLE);
            next.setTranslationX(width);
            next.bringToFront();
            next.animate()
                .translationX(0f)
                .setDuration(340L)
                .setInterpolator(new FastOutSlowInInterpolator())
                .withLayer()
                .withEndAction(() -> {
                    current.setVisibility(View.GONE);
                    current.setTranslationX(0f);
                    next.setTranslationX(0f);
                    page = target;
                    animating = false;
                })
                .start();
        }
        else {
            next.setVisibility(View.VISIBLE);
            next.setTranslationX(0f);
            next.bringToFront();
            current.bringToFront();
            current.setTranslationX(0f);
            current.animate()
                .translationX(width)
                .setDuration(300L)
                .setInterpolator(new FastOutSlowInInterpolator())
                .withLayer()
                .withEndAction(() -> {
                    current.setVisibility(View.GONE);
                    current.setTranslationX(0f);
                    next.setTranslationX(0f);
                    page = target;
                    animating = false;
                })
                .start();
        }
    }

    private void finishWizard() {
        markDone(this);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    @Override
    public void onBackPressed() {
        if (animating) return;
        if (page > PAGE_WELCOME) {
            showPage(page - 1, false);
        }
        else {
            super.onBackPressed();
        }
    }

    private int dp(int value) {
        return (int)(getResources().getDisplayMetrics().density * value + 0.5f);
    }
}
