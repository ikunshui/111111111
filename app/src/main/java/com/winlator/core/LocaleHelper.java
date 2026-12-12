package com.winlator.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.LocaleList;

import androidx.preference.PreferenceManager;

import java.util.Locale;

public class LocaleHelper {
    private static final String[] supportedLocales = {"en_US", "pt_BR", "ru_RU", "zh_CN"};

    public static int getLocaleIndex(Context context) {
        Configuration configuration = context.getResources().getConfiguration();
        LocaleList localeList = configuration.getLocales();
        String locale = !localeList.isEmpty() ? localeList.get(0).toString() : "";

        for (int i = 0; i < supportedLocales.length; i++) {
            if (locale.startsWith(supportedLocales[i].substring(0, 2))) return i;
        }
        return 0;
    }

    public static Context setSystemLocale(Context context) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        int index = preferences.getInt("lc_index", -1);
        // 未设置时默认中文（本机系统语言可能不是中文）
        if (index < 0) index = 3;
        if (index >= supportedLocales.length) return context;
        Locale locale = new Locale(supportedLocales[index].substring(0, 2));
        Locale.setDefault(locale);

        Configuration configuration = context.getResources().getConfiguration();
        configuration.setLocale(locale);
        configuration.setLayoutDirection(locale);
        return context.createConfigurationContext(configuration);
    }

    public static void setEnvVars(EnvVars envVars) {
        setEnvVars(envVars, null);
    }

    /**
     * @param rootDir rootfs 根目录，可为 null（不校验 locale 是否存在）。
     */
    public static void setEnvVars(EnvVars envVars, java.io.File rootDir) {
        String tag = null;
        Locale locale = Locale.getDefault();
        for (String name : supportedLocales) {
            if (locale.toString().startsWith(name.substring(0, 2))) {
                tag = name+".UTF-8";
                break;
            }
        }
        if (tag == null) tag = "en_US.UTF-8";

        // rootfs 里没有这个 locale 时 glibc 的 setlocale 会静默失败，wine 随后退回 C/POSIX，
        // 8 位字符串按 1252 解释 —— 中文文件名就成乱码。
        // 这里只在"确定没有"的情况下才换成本一定存在的 C.UTF-8；
        // 中文代码页另有注册表 936 兜底，所以换 locale 不会让中文 Windows 应用出问题。
        if (rootDir != null && !localeExists(rootDir, tag)) {
            if (localeExists(rootDir, "C.UTF-8")) tag = "C.UTF-8";
        }

        // LANG 和 LC_ALL 都写：只写 LC_ALL 时，某些程序读 LANG 仍是 C。
        envVars.put("LANG", tag);
        envVars.put("LC_ALL", tag);
    }

    /**
     * 判断 rootfs 里是否真的有这个 locale。
     * 打包成 locale-archive 时无法逐个判断，一律认为"有"，避免误判把中文换掉。
     */
    private static boolean localeExists(java.io.File rootDir, String tag) {
        try {
            java.io.File archive = new java.io.File(rootDir, "/usr/lib/locale/locale-archive");
            if (archive.isFile() && archive.length() > 0) return true;

            String[] names = {tag, tag.toLowerCase(Locale.ENGLISH), tag.replace("-", "")};
            for (String name : names) {
                if (new java.io.File(rootDir, "/usr/lib/locale/"+name).isDirectory()) return true;
            }
            return false;
        }
        catch (Throwable t) {
            return true;
        }
    }
}
