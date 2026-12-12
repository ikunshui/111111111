package com.winlator.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import com.winlator.win32.MSBitmap;
import com.winlator.xenvironment.RootFS;
import com.winlator.xserver.ScreenInfo;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

public abstract class WineThemeManager {
    public enum Theme {LIGHT, DARK}
    public enum BackgroundType {IMAGE, COLOR}
    public static final String DEFAULT_WALLPAPER_ID = "wallpaper-1";
    // 默认主题必须带上壁纸段。以前是三段式（只有 window,type,color），
    // 解析时尾巴被当成"用户壁纸"，而用户壁纸文件通常不存在，最后生成出一张全黑壁纸。
    public static final String DEFAULT_DESKTOP_THEME = Theme.LIGHT+","+BackgroundType.IMAGE+",#0277bd,"+DEFAULT_WALLPAPER_ID;

    public static class ThemeInfo {
        public final Theme theme;
        public final BackgroundType backgroundType;
        public final int backgroundColor;
        public final String wallpaperId;

        public ThemeInfo(String value) {
            String[] values = value.split(",");
            theme = Theme.valueOf(values[0]);

            if (values.length < 3) {
                backgroundColor = Color.parseColor(values[1]);
                backgroundType = BackgroundType.IMAGE;
            }
            else {
                backgroundType = BackgroundType.valueOf(values[1]);
                backgroundColor = Color.parseColor(values[2]);
            }

            // 关键：旧的三段式主题（"LIGHT,IMAGE,#0277bd"）尾巴是颜色值，
            // 以前会被当成 user-wallpaper —— 而用户壁纸文件通常根本不存在，
            // 结果生成出一张空白（全黑）壁纸，桌面就是纯黑。现在只有明确写了
            // user-wallpaper 才走用户壁纸，其余一律回落内置壁纸。
            String lastValue = values[values.length-1];
            if (lastValue.startsWith("wallpaper-")) wallpaperId = lastValue;
            else if (lastValue.equals("user-wallpaper")) wallpaperId = "user-wallpaper";
            else wallpaperId = DEFAULT_WALLPAPER_ID;
        }
    }

    public static void apply(Context context, ThemeInfo themeInfo, ScreenInfo screenInfo) {
        File rootDir = RootFS.find(context).getRootDir();
        File userRegFile = new File(rootDir, RootFS.WINEPREFIX+"/user.reg");
        String background = Color.red(themeInfo.backgroundColor)+" "+Color.green(themeInfo.backgroundColor)+" "+Color.blue(themeInfo.backgroundColor);

        // 先生成壁纸文件；失败也绝不能跳过下面的配色写入，
        // 否则整个桌面会既没有壁纸、也没有主题色，只剩一片黑。
        boolean wallpaperReady = false;
        if (themeInfo.backgroundType == BackgroundType.IMAGE) {
            try {
                createWallpaperBMPFile(context, themeInfo.wallpaperId, screenInfo);
                wallpaperReady = new File(rootDir, RootFS.USER_CACHE_PATH+"/wallpaper.bmp").length() > 0;
            }
            catch (Throwable ignored) {
                wallpaperReady = false;
            }
        }

        try (WineRegistryEditor registryEditor = new WineRegistryEditor(userRegFile)) {
            if (themeInfo.backgroundType == BackgroundType.IMAGE && wallpaperReady) {
                registryEditor.setStringValue("Control Panel\\Desktop", "Wallpaper", RootFS.getDosUserCachePath()+"\\wallpaper.bmp");
                registryEditor.setStringValue("Control Panel\\Desktop", "WallpaperStyle", "2");
                registryEditor.setStringValue("Control Panel\\Desktop", "TileWallpaper", "0");
            }
            else registryEditor.removeValue("Control Panel\\Desktop", "Wallpaper");

            if (themeInfo.theme == Theme.LIGHT) {
                registryEditor.setStringValue("Control Panel\\Colors", "ActiveBorder", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "ActiveTitle", "96 125 139");
                registryEditor.setStringValue("Control Panel\\Colors", "Background", background);
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonAlternateFace", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonDkShadow", "158 158 158");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonFace", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonHilight", "224 224 224");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonLight", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonShadow", "158 158 158");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonText", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "GradientActiveTitle", "96 125 139");
                registryEditor.setStringValue("Control Panel\\Colors", "GradientInactiveTitle", "117 117 117");
                registryEditor.setStringValue("Control Panel\\Colors", "GrayText", "158 158 158");
                registryEditor.setStringValue("Control Panel\\Colors", "Hilight", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "HilightText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "HotTrackingColor", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveBorder", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveTitle", "117 117 117");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveTitleText", "200 200 200");
                registryEditor.setStringValue("Control Panel\\Colors", "InfoText", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "InfoWindow", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "Menu", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuBar", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuHilight", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuText", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "Scrollbar", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "TitleText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "Window", "245 245 245");
                registryEditor.setStringValue("Control Panel\\Colors", "WindowFrame", "158 158 158");
                registryEditor.setStringValue("Control Panel\\Colors", "WindowText", "0 0 0");
            }
            else if (themeInfo.theme == Theme.DARK) {
                registryEditor.setStringValue("Control Panel\\Colors", "ActiveBorder", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "ActiveTitle", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "Background", background);
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonAlternateFace", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonDkShadow", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonFace", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonHilight", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonLight", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonShadow", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "ButtonText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "GradientActiveTitle", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "GradientInactiveTitle", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "GrayText", "117 117 117");
                registryEditor.setStringValue("Control Panel\\Colors", "Hilight", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "HilightText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "HotTrackingColor", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveBorder", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveTitle", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "InactiveTitleText", "117 117 117");
                registryEditor.setStringValue("Control Panel\\Colors", "InfoText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "InfoWindow", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "Menu", "33 33 33");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuBar", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuHilight", "2 136 209");
                registryEditor.setStringValue("Control Panel\\Colors", "MenuText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "Scrollbar", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "TitleText", "255 255 255");
                registryEditor.setStringValue("Control Panel\\Colors", "Window", "48 48 48");
                registryEditor.setStringValue("Control Panel\\Colors", "WindowFrame", "0 0 0");
                registryEditor.setStringValue("Control Panel\\Colors", "WindowText", "255 255 255");
            }
        }
    }

    private static void createWallpaperBMPFile(Context context, String wallpaperId, ScreenInfo screenInfo) {
        final int outputHeight = 480;
        int outputWidth = (int)Math.ceil(((float)outputHeight / screenInfo.height) * screenInfo.width);

        Bitmap outputBitmap = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Canvas canvas = new Canvas(outputBitmap);

        // 先铺一层不透明底色。
        // Bitmap.createBitmap 得到的画布是全透明的，只要下面任一分支没把画布画满，
        // 写出的 BMP 就是纯黑 —— 表现就是"桌面一片黑，连壁纸都没有"。
        canvas.drawColor(0xFF0277BD);

        boolean drawn = false;

        // 1) 用户自定义壁纸：文件不存在或解码失败都不算数
        if ("user-wallpaper".equals(wallpaperId)) {
            File userWallpaperFile = getUserWallpaperFile(context);
            if (userWallpaperFile.isFile()) {
                Bitmap image = null;
                try {
                    image = BitmapFactory.decodeFile(userWallpaperFile.getPath());
                }
                catch (Throwable ignored) {
                }
                if (image != null && image.getWidth() > 0 && image.getHeight() > 0) {
                    Rect srcRect = new Rect(0, 0, image.getWidth(), image.getHeight());
                    Rect dstRect = new Rect(0, 0, outputWidth, outputHeight);
                    canvas.drawBitmap(image, srcRect, dstRect, paint);
                    drawn = true;
                }
            }
        }

        // 2) 内置壁纸：指定的那张不可用时依次回退，最后一定落到 DEFAULT_WALLPAPER_ID
        if (!drawn) {
            if (wallpaperId != null && wallpaperId.startsWith("wallpaper-")) {
                drawn = drawAssetWallpaper(context, wallpaperId, canvas, paint, outputWidth, outputHeight);
            }
            if (!drawn) {
                drawn = drawAssetWallpaper(context, DEFAULT_WALLPAPER_ID, canvas, paint, outputWidth, outputHeight);
            }
        }

        RootFS rootFS = RootFS.find(context);
        MSBitmap.create(outputBitmap, new File(rootFS.getRootDir(), RootFS.USER_CACHE_PATH +"/wallpaper.bmp"));
    }

    /**
     * 把 assets/wallpapers/<id> 画到画布上。
     * 资源缺失、config.json 损坏、图片解码失败等情况一律返回 false，由调用方回退，
     * 绝不留下半张空白（全黑）的壁纸。
     */
    private static boolean drawAssetWallpaper(Context context, String wallpaperId,
                                              Canvas canvas, Paint paint,
                                              int outputWidth, int outputHeight) {
        String wallpaperDir = "wallpapers/"+wallpaperId;
        JSONObject config;
        try {
            String text = FileUtils.readString(context, wallpaperDir+"/config.json");
            if (text == null) return false;
            config = new JSONObject(text);
        }
        catch (Throwable e) {
            return false;
        }

        Bitmap wallpaperBitmap = null;
        try {
            wallpaperBitmap = ImageUtils.getBitmapFromAsset(context, wallpaperDir+"/image.png");
        }
        catch (Throwable ignored) {
        }
        if (wallpaperBitmap == null || wallpaperBitmap.getWidth() <= 0) return false;

        int primaryColor;
        int secondaryColor;
        try {
            primaryColor = Color.parseColor(config.optString("primaryColor", "#0277bd"));
        }
        catch (Throwable e) {
            primaryColor = 0xFF0277BD;
        }
        try {
            secondaryColor = Color.parseColor(config.optString("secondaryColor", "#01579b"));
        }
        catch (Throwable e) {
            secondaryColor = 0xFF01579B;
        }

        String orientation = config.optString("orientation", "none");
        float scale = (float)config.optDouble("scale", 1.0);
        paint.setStyle(Paint.Style.FILL);

        if (orientation.equals("horizontal")) {
            paint.setColor(primaryColor);
            canvas.drawRect(0, 0, outputWidth * 0.5f, outputHeight, paint);
            paint.setColor(secondaryColor);
            canvas.drawRect(outputWidth * 0.5f, 0, outputWidth, outputHeight, paint);
        }
        else if (orientation.equals("vertical")) {
            paint.setColor(primaryColor);
            canvas.drawRect(0, 0, outputWidth, outputHeight * 0.5f, paint);
            paint.setColor(secondaryColor);
            canvas.drawRect(0, outputHeight * 0.5f, outputWidth, outputHeight, paint);
        }

        float targetSize = outputHeight * scale;
        float centerX = (outputWidth - targetSize) * 0.5f;
        float centerY = (outputHeight - targetSize) * 0.5f;
        Rect srcRect = new Rect(0, 0, wallpaperBitmap.getWidth(), wallpaperBitmap.getHeight());
        RectF dstRect = new RectF(centerX, centerY, centerX + targetSize, centerY + targetSize);
        canvas.drawBitmap(wallpaperBitmap, srcRect, dstRect, paint);
        return true;
    }

    public static File getUserWallpaperFile(Context context) {
        return new File(RootFS.find(context).getRootDir(), RootFS.USER_CONFIG_PATH +"/user-wallpaper.png");
    }
}
