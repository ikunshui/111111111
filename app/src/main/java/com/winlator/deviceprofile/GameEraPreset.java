package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏年代预设：把"这个年代的游戏在手机上要怎么跑"翻译成容器级配置。
 *
 * 只负责规则表表达不了的部分（Direct3D 包装器 / 帧率上限 / DirectDraw / 最大显存），
 * 环境变量交给 assets/deviceprofile/rules.json 里的设备规则，预设本身不碰 env。
 *
 * 三条铁律（0.5.0 起）：
 * 1. **不动 DXVK 版本**：DXVK 2.4.1 兼容性最好，无脑降 2.3.1 会让别的游戏花屏/闪退；
 *    只有「现代」档会强制换 VKD3D，因为 DXVK 根本不实现 D3D12。
 * 2. **锁帧是用户的选择**：预设只负责把勾选框默认勾上，勾不勾由用户在 UI 决定。
 * 3. **选了预设就以预设为主**：这些键直接覆盖容器里的旧值，不再"只填空缺"。
 *
 * 11.5 起新增「2D 游戏」档（TWO_D）：2D / 文字 / 视觉小说 / galgame，不按年代细分。
 * **警告：游戏里只要有 3D 场景（哪怕只是 3D 过场或 3D 人物立绘）就不要选这一档**，
 * 它刻意绕开 3D 管线：WineD3D + OpenGL、关 D8VK、关 Zink，3D 游戏选了会黑屏或直接崩。
 *
 * 数据来源：用户 OPPO K9（Snapdragon 768G）容器 2 的实测配置，其它设备可能要按年代微调，
 * 所以这里的数值都留成常量，方便按机型覆盖。
 *
 * 纯 Java，不引用 R / android.*，可以直接进 DeviceProfileSelfTest。
 */
public final class GameEraPreset {
    /** 自定义：不套预设，完全按用户/设备规则走。 */
    public static final String CUSTOM = "";
    /** 古董游戏：DX7 ~ DX8 早期，约 1998-2003。 */
    public static final String CLASSIC = "dx8";
    /** 怀旧游戏：DX9 时代，约 2004-2010。 */
    public static final String RETRO = "dx9";
    /**
     * 2D / 文字 / 视觉小说 / galgame（含 Ren'Py 这类 Python 引擎），不按年代细分。
     *
     * **游戏里只要有 3D 场景（3D 过场、3D 人物立绘、3D 背景）就不要选这一档**：
     * 这一档故意绕开 3D 管线（WineD3D + OpenGL、关 D8VK、不用 Zink），
     * 3D 游戏套上去大概率黑屏或 c0000005。
     */
    public static final String TWO_D = "2d";
    /**
     * 新 2D：Ren'Py / galgame / 视觉小说这一代（《心跳文学部》那类）。
     *
     * 和 {@link #TWO_D} 的区别：这代引擎跑在 SDL2 + OpenGL 上，**最低要求 Windows 7**，
     * 原生分辨率普遍 720p 起步。套老 2D 的 XP + 1024x768 只会得到满屏糊字。
     */
    public static final String TWO_D_MODERN = "2d-new";
    /** 十年前的游戏：DX10 / DX11，约 2011-2016。 */
    public static final String TENS = "dx11";
    /** 现代游戏：DX12 / Vulkan，约 2017 至今。 */
    public static final String MODERN = "dx12";

    /** 下拉框里的预设顺序，与值为空的自定义项分开维护。 */
    public static final String[] IDS = {CLASSIC, RETRO, TWO_D, TWO_D_MODERN, TENS, MODERN};

    /** 古董游戏建议的锁帧值：老游戏物理/动画常与帧率绑定，跑 60 反而会出错。 */
    public static final int CLASSIC_FRAME_RATE = 30;

    // ===================== 显存：年代硬件映射 =====================
    //
    // 显存上限是"老游戏黑屏 / 内存越界"的第一号开关：当年 64~128MB 显卡的游戏会拿
    // 可用显存去算能不能分配表面，报多了就创建失败（黑屏只剩声音），报少了纹理被挤掉
    // （贴图糊、模型消失）。现代 Wine/DXVK 自己有基础开销，不能真给当年的几十兆，
    // 所以这里按年代给"安全放大"后的值：
    //
    // | 年代        | 显存上限 | 依据                                      |
    // |-------------|----------|-------------------------------------------|
    // | 古董 98-03  | 1GB      | 实机跑通罪恶都市                          |
    // | 怀旧 04-10  | 1GB      | D3D9 时代纹理不大，DXVK 自己还要留后缓冲   |
    // | 2D 老游戏   | 1GB      | DirectDraw / cnc-ddraw，同上               |
    // | 十年前 11-16| 2GB      | D3D10/11 纹理翻倍                         |
    // | 现代 / 新2D | 4GB 天花 | 不主动压，只挡住"无限申请"                 |
    //
    // **两端必须写同一个数**（DXVK 的 dxgi/d3d9.maxDeviceMemory 与 Vulkan 侧的
    // TU_OVERRIDE_HEAP_SIZE / Vortek maxDeviceMemory）：只写一边就会出现"游戏以为有 1GB、
    // 驱动其实给了 3GB"这种错位，交换链和后缓冲对不上，画面直接黑。

    /** 古董（1998-2003）：D3D7/8 + RenderWare，1GB 实测跑通罪恶都市。 */
    public static final int CAP_CLASSIC_MB = 1024;
    /** 怀旧（2004-2010）：D3D9。 */
    public static final int CAP_RETRO_MB = 1024;
    /** 十年前（2011-2016）：D3D10/11 纹理更大。 */
    public static final int CAP_TENS_MB = 2048;
    /** 现代 / 新 2D：不主动压，只留 4GB 天花板防止无限申请。 */
    public static final int CAP_MODERN_MB = 4096;
    /** 兼容旧名：古董档的显存上限。 */
    public static final int COMPAT_MAX_DEVICE_MEMORY_MB = CAP_CLASSIC_MB;
    /** 物理内存兜底下限：低于它连交换链和后缓冲都建不出来，宁可少给也不能给到 0。 */
    public static final int MIN_DEVICE_MEMORY_MB = 512;
    /** 物理内存兜底系数：显存池最多占物理内存的 1/3，剩下的留给安卓系统和游戏本体的堆。 */
    public static final int RAM_BUDGET_DIVISOR = 3;
    /** 兜底结果的取整粒度：配置里出现 2304MB 这种数比 2465MB 好排查。 */
    public static final int MEMORY_ROUNDING_MB = 256;

    /**
     * "用户没设过才写"的键。0.6.0 起显存上限不再算在这里：
     * 它现在是年代硬件映射的一部分（每档一个固定值），而且必须和 Vulkan 侧同值，
     * 只填空缺会导致"旧容器里那个 1024 永远压着新档位"，两端还会对不上。
     */
    public static boolean isFillOnlyKey(String key) {
        return false;
    }

    /**
     * 这一档的显存上限（MB）。0 = 自定义档，什么都不写。
     *
     * 2026-12-13 起废弃"怀旧档不压显存"的旧结论：那次全黑是因为只压了 DXVK 一侧、
     * Vulkan 池没跟着压，两端数值对不上；现在两端强制同值（见 {@link #envVars}），
     * 显存上限反而成了 D3D9 老游戏不黑屏的命门。
     */
    public static int maxDeviceMemoryMb(String era) {
        switch (normalize(era)) {
            case CLASSIC: return CAP_CLASSIC_MB;
            case RETRO: return CAP_RETRO_MB;
            case TWO_D: return CAP_CLASSIC_MB;
            case TENS: return CAP_TENS_MB;
            case TWO_D_MODERN:
            case MODERN: return CAP_MODERN_MB;
            default: return 0;
        }
    }

    /**
     * 带宽底后的显存上限：物理内存吃紧时按物理内存的 1/4 往下压，但绝不低于
     * {@link #MIN_DEVICE_MEMORY_MB}。物理内存未知（0 / 负数）时按年代值原样给。
     *
     * 目的很直接：显存池只是驱动侧的"账本"，真分配失败时安卓会直接把进程 OOM 干掉，
     * 所以宁可给游戏报一个偏小的数，也不能让它把手机顶爆。
     */
    public static int maxDeviceMemoryMb(String era, int physicalRamMb) {
        int cap = maxDeviceMemoryMb(era);
        if (cap <= 0) return 0;
        if (physicalRamMb > 0) {
            int budget = Math.max(MIN_DEVICE_MEMORY_MB, physicalRamMb / RAM_BUDGET_DIVISOR);
            budget = Math.max(MIN_DEVICE_MEMORY_MB,
                (budget / MEMORY_ROUNDING_MB) * MEMORY_ROUNDING_MB);
            cap = Math.min(cap, budget);
        }
        return cap;
    }

    /** 这一档是否需要写显存上限（自定义档不写）。 */
    public static boolean wantsVideoMemoryCap(String era) {
        return maxDeviceMemoryMb(era) > 0;
    }

    /** 显存上限的界面写法："1GB" / "2GB" / "4GB"；自定义档返回空串。 */
    public static String memoryLabel(String era) {
        return memoryLabel(era, 0);
    }

    public static String memoryLabel(String era, int physicalRamMb) {
        int mb = maxDeviceMemoryMb(era, physicalRamMb);
        if (mb <= 0) return "";
        return (mb % 1024 == 0) ? (mb / 1024) + "GB" : mb + "MB";
    }

    /*
     * 11.4.1 起预设不再挂 cnc-ddraw：
     * 实机上 GTA VC 挂着 cnc-ddraw + 1024MB 显存上限直接黑屏闪退，
     * 这几项"优化"在老的 D3D8 游戏上弊大于利，全部删除。
     *
     * 下面三条只用于清理旧版本写进容器的遗留值（升级后自动恢复），不再写入。
     */
    /** 旧版本钉过的 DXVK 版本。 */
    public static final String LEGACY_PINNED_DXVK_VERSION = "2.3.1";
    /** 旧版本强加过的显存上限。 */
    public static final String LEGACY_MAX_DEVICE_MEMORY_MB = "1024";
    /** 旧版本强挂的 DirectDraw 包装器。 */
    public static final String LEGACY_DDRAW_WRAPPER = "cnc-ddraw";

    /** 预设会写入 dxwrapperConfig 的全部键（切回自定义时按这些键清理）。 */
    private static final String[] DXVK_KEYS = {"framerate", "ddrawWrapper", "maxDeviceMemory"};
    /** 预设会写入 Turnip graphicsDriverConfig 的键。 */
    private static final String[] TURNIP_KEYS = {"maxDeviceMemory"};

    private GameEraPreset() {}

    /** 空 / 未知值统一落到 CUSTOM，调用方不用再判 null。 */
    public static String normalize(String era) {
        if (era == null) return CUSTOM;
        String value = era.trim().toLowerCase(Locale.ENGLISH);
        for (String id : IDS) if (id.equals(value)) return id;
        return CUSTOM;
    }

    public static boolean isPreset(String era) {
        return !normalize(era).equals(CUSTOM);
    }

    /** 32 位老游戏关注的 DX7–DX9 两档（稳定/流畅模式）。 */
    public static boolean isOldGameEra(String era) {
        String normalized = normalize(era);
        return CLASSIC.equals(normalized) || RETRO.equals(normalized);
    }

    /**
     * 这一档拥有（可以强制覆盖）的 dxwrapperConfig 键：切回自定义时按这些键清场。
     * 年代 × SoC 矩阵里各档写的东西不同，这里必须跟着矩阵走。
     */
    public static String[] dxwrapperKeys(String era) {
        return dxwrapperKeys(era, SOC_UNKNOWN);
    }

    public static String[] dxwrapperKeys(String era, String soc) {
        String normalized = normalize(era);
        java.util.List<String> keys = new java.util.ArrayList<>();
        if (wantsVideoMemoryCap(normalized)) keys.add("maxDeviceMemory");
        if (CLASSIC.equals(normalized)) keys.add("framerate");
        if (!ddrawWrapper(normalized, soc).isEmpty()) keys.add("ddrawWrapper");
        if (!dxvkVersion(normalized, soc).isEmpty()) keys.add("version");
        return keys.toArray(new String[0]);
    }

    /** 这一档拥有的 Vulkan 侧配置键（Turnip / Vortek 共用 maxDeviceMemory）。 */
    public static String[] turnipKeys(String era) {
        return wantsVideoMemoryCap(era) ? new String[]{"maxDeviceMemory"} : new String[0];
    }

    /**
     * 这一档默认的 Windows 版本（WinVersions 的 identifier）。
     * 红警2/CS1.6 这类游戏在 Win10 下会直接起不来，所以必须跟着年代走。
     */
    public static String winVersion(String era) {
        switch (normalize(era)) {
            case CLASSIC:
            case RETRO:
            case TWO_D:
                return "winxp";
            case TWO_D_MODERN:
                // Ren'Py 7/8 这一代在 Win7 上够用，但用户实测过 Win10 更稳（中文字体渲染/SDL2 音频都更少毛病）。
                return "win10";
            case TENS:
                return "win7";
            case MODERN:
            default:
                return "win10";
        }
    }

    /**
     * 这一档默认的容器分辨率。
     * 古董档锁 800x600：老游戏在高分辨率下纹理/显存分配容易出问题。
     */
    public static String screenSize(String era) {
        switch (normalize(era)) {
            case CLASSIC:
                return "800x600";
            case RETRO:
            case TWO_D:
                return "1024x768";
            case TWO_D_MODERN:
                // 这一代 galgame 原生基本 16:9（720p 起步）。给 1080p 让 Ren'Py 自己重排 UI，
                // 中文小字在高分屏上才不糊；2D 场景渲染成本极低，多出来的像素不心疼。
                return "1920x1080";
            case TENS:
            case MODERN:
            default:
                return "1280x720";
        }
    }

    public static Map<String, String> dxwrapperConfig(String era) {
        return dxwrapperConfig(era, true);
    }

    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate) {
        return dxwrapperConfig(era, lockFrameRate, SOC_UNKNOWN);
    }

    /**
     * 写进 dxwrapperConfig 的键值。调用方按"预设为主"直接覆盖，不再只填空缺。
     *
     * @param lockFrameRate 用户是否勾了"锁 30 帧"；只有勾了才写 framerate。
     *                      DXVK 版本一律不写（2.4.1 兼容性更好）。
     */
    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate, String soc) {
        return dxwrapperConfig(era, lockFrameRate, soc, 0);
    }

    /**
     * 写进 dxwrapperConfig 的键值（带物理内存兜底）。
     *
     * maxDeviceMemory 会被 DXVKConfigDialog 展开成
     * {@code dxgi.maxDeviceMemory / dxgi.maxSharedMemory / d3d9.maxDeviceMemory / d3d11.maxDeviceMemory}
     * ——Direct3D 侧"骗游戏"的那一半，另一半在 Vulkan 侧（{@link #envVars}）。
     */
    public static Map<String, String> dxwrapperConfig(String era, boolean lockFrameRate, String soc,
                                                     int physicalRamMb) {
        Map<String, String> config = new LinkedHashMap<>();
        String normalized = normalize(era);
        String ddraw = ddrawWrapper(normalized, soc);
        if (!ddraw.isEmpty()) config.put("ddrawWrapper", ddraw);
        String version = dxvkVersion(normalized, soc);
        if (!version.isEmpty()) config.put("version", version);
        int cap = maxDeviceMemoryMb(normalized, physicalRamMb);
        if (cap > 0) {
            // RenderWare / 早期 2D 引擎会把显存上限当成可用显存来算表面：
            // 不压就会申请失败（爆显存 / 黑屏 / c0000005）。
            config.put("maxDeviceMemory", String.valueOf(cap));
        }
        if (CLASSIC.equals(normalized) && lockFrameRate) {
            config.put("framerate", String.valueOf(CLASSIC_FRAME_RATE));
        }
        return Collections.unmodifiableMap(config);
    }

    /**
     * 要写进 Turnip 驱动配置（graphicsDriverConfig 第一段）的键值。
     *
     * - 古董 / 怀旧 / 2D 压到 1GB（TU_OVERRIDE_HEAP_SIZE），和 DXVK 的 dxgi.maxDeviceMemory 保持一致；
     * - 呈现模式（presentMode）故意不动：它由 TurnipConfigDialog 统一管理，
     *   预设再写一遍会和用户手改的配置打架。
     */
    public static Map<String, String> turnipConfig(String era) {
        return turnipConfig(era, 0);
    }

    public static Map<String, String> turnipConfig(String era, int physicalRamMb) {
        Map<String, String> config = new LinkedHashMap<>();
        int cap = maxDeviceMemoryMb(normalize(era), physicalRamMb);
        if (cap > 0) config.put("maxDeviceMemory", String.valueOf(cap));
        return Collections.unmodifiableMap(config);
    }

    /**
     * 预设写的环境变量。
     *
     * 古董档只关 mesa_glthread（GL 多线程在老游戏上容易死锁）。
     * 2D 档额外塞三个 Ren'Py 变量：它们对非 Ren'Py 游戏完全无害（没人读），
     * 但对 galgame 是最有效的兼容开关：
     * - RENPY_LESS_MEMORY=1    降低纹理/内存占用，手机上"爆显存"主要靠它；
     * - RENPY_GL_VSYNC=0       关垂直同步，模拟器里强制 60Hz 等待只会让画面更卡；
     * - RENPY_DISABLE_JOYSTICK=1 防止手柄被识别成鼠标乱点（Ren'Py 的经典问题）。
     */
    public static Map<String, String> envVars(String era) {
        return envVars(era, SOC_UNKNOWN, 0);
    }

    /**
     * 预设写的环境变量（含 Vulkan 侧显存池）。
     *
     * TU_OVERRIDE_HEAP_SIZE 是 Turnip（freedreno）用来限制 Vulkan 堆大小的开关，
     * 这里写的值和 DXVK 侧 maxDeviceMemory **是同一个数**，两边必须一致：
     * 只压一边 = 游戏以为有 X、驱动其实给了 Y，交换链/后缓冲分配直接失败（黑屏）。
     *
     * Mali（天玑/麒麟）不走 Turnip 的 Vulkan 池（VirGL 是 GL 直通，Vortek 有自己的
     * maxDeviceMemory 配置项），所以这一支不写这个环境变量，只保留 D3D 侧的显存上限。
     */
    public static Map<String, String> envVars(String era, String soc, int physicalRamMb) {
        Map<String, String> env = new LinkedHashMap<>();
        String normalized = normalize(era);
        if (CLASSIC.equals(normalized) || RETRO.equals(normalized)
            || TWO_D.equals(normalized) || TWO_D_MODERN.equals(normalized)) {
            // 老游戏 / 2D 在 GL 多线程渲染下容易死锁：强制关掉 glthread。
            env.put("mesa_glthread", "false");
        }
        if (TWO_D.equals(normalized) || TWO_D_MODERN.equals(normalized)) {
            env.put("RENPY_LESS_MEMORY", "1");
            env.put("RENPY_GL_VSYNC", "0");
            env.put("RENPY_DISABLE_JOYSTICK", "1");
        }
        int cap = maxDeviceMemoryMb(normalized, physicalRamMb);
        if (cap > 0 && !isMali(soc)) {
            env.put("TU_OVERRIDE_HEAP_SIZE", String.valueOf(cap));
        }
        return Collections.unmodifiableMap(env);
    }

    /**
     * 需要从容器环境变量里删掉的键（"现代变量"）：古董/怀旧/2D 档删。
     * mesa_glthread 不在这里：它由 envVars() 直接改成 false，保留这个键更好排查。
     */
    public static String[] envVarsToRemove(String era) {
        String normalized = normalize(era);
        if (!CLASSIC.equals(normalized) && !RETRO.equals(normalized)
            && !TWO_D.equals(normalized) && !TWO_D_MODERN.equals(normalized)) return new String[0];
        return new String[]{"ZINK_DESCRIPTORS", "ZINK_DEBUG"};
    }

    // ===================== 年代 × SoC 驱动矩阵 =====================
    //
    // 同一个年代在 Adreno 和 Mali 上要用完全不同的驱动组合，这是 2026-12-13 实机穷举出来的：
    //
    // | 年代        | Adreno（骁龙）              | Mali（天玑/麒麟）        |
    // |-------------|-----------------------------|--------------------------|
    // | 2D 老游戏   | VirGL + WineD3D + cnc-ddraw | 同左                     |
    // | 2D 新游戏   | Gladio（包装器不动）        | VirGL                    |
    // | 古董 DX7-8  | Vortek + Gladio + D8VK 关   | VirGL + WineD3D          |
    // | 怀旧 DX9    | Vortek + Gladio（20~30 帧） | VirGL + WineD3D          |
    // | 十年前 DX11 | Turnip + DXVK 2.3.1         | VirGL（只求能进）        |
    // | 现代 DX12   | Turnip + VKD3D              | VirGL + 弹窗警告         |
    //
    // Gladio 是 OpenGL→GLES 的包装层，只在 Adreno 原生 GLES 上稳；Mali 上出图要靠 VirGL，
    // 这也是仓库里一直以来的结论（DeviceBlacklist 里 Mali 的相关规则同源）。
    // Vortek 与 Gladio 同属厂商栈，能共存；Turnip 是 freedreno，和老 3D 游戏里的 Gladio
    // 抢 GPU 会黑屏（2026-12-13 圣安地列斯），但 2D / Ren'Py 上 Turnip + Gladio 实测正常
    // （同日心跳文学部），所以它只写在预设说明里，不进黑名单。

    /** 驱动标识：与 com.winlator.container.GraphicsDrivers 的常量值保持一致（本类保持纯 Java）。 */
    public static final String VULKAN_TURNIP = "turnip";
    public static final String VULKAN_VORTEK = "vortek";
    public static final String OPENGL_VIRGL = "virgl";
    public static final String OPENGL_GLADIO = "gladio";

    /** 骁龙 / Adreno：走原生 GLES 的那一套。 */
    public static final String SOC_ADRENO = "adreno";
    /** 天玑 / 麒麟：Mali，Gladio 不可用，只能靠 VirGL。 */
    public static final String SOC_MALI = "mali";
    /** 指纹里读不到 GPU：按 Adreno 处理（绝大多数设备），要保底请显式传 SOC_MALI。 */
    public static final String SOC_UNKNOWN = "";

    /** 从设备指纹判断 SoC 家族（纯 Java，自检里可以直接构造 DeviceFingerprint 验证）。 */
    public static String socFamily(DeviceFingerprint fingerprint) {
        if (fingerprint == null) return SOC_UNKNOWN;
        return socFamily(fingerprint.get(DeviceFingerprint.GL_RENDERER),
            fingerprint.get(DeviceFingerprint.GL_VENDOR),
            fingerprint.adrenoModel(),
            fingerprint.get(DeviceFingerprint.SOC_MODEL));
    }

    /**
     * 判断 SoC 家族：先看 GL renderer/vendor，再看 adreno 型号，最后看 SoC 型号。
     * 判不出来返回 SOC_UNKNOWN，由 {@link #isMali(String)} 决定兜底。
     */
    public static String socFamily(String glRenderer, String glVendor, int adrenoModel, String socModel) {
        String renderer = glRenderer == null ? "" : glRenderer.toLowerCase(Locale.ENGLISH);
        String vendor = glVendor == null ? "" : glVendor.toLowerCase(Locale.ENGLISH);
        String soc = socModel == null ? "" : socModel.toLowerCase(Locale.ENGLISH);
        if (adrenoModel > 0 || renderer.contains("adreno") || vendor.contains("adreno")
            || soc.contains("qcom") || soc.contains("qualcomm") || soc.contains("sm7")
            || soc.contains("sm8") || soc.contains("sdm")) {
            return SOC_ADRENO;
        }
        if (renderer.contains("mali") || renderer.contains("immortalis") || renderer.contains("xclipse")
            || vendor.contains("arm") || soc.contains("mediatek") || soc.contains("mt6")
            || soc.contains("mt8") || soc.contains("dimensity") || soc.contains("kirin")
            || soc.contains("hi6") || soc.contains("hi3")) {
            return SOC_MALI;
        }
        return SOC_UNKNOWN;
    }

    /** 只有明确判成 Mali 才走 Mali 分支；未知一律按 Adreno 处理。 */
    public static boolean isMali(String soc) {
        return SOC_MALI.equals(soc);
    }

    /** 强制使用的 Vulkan 驱动；空串表示不动用户的选择。 */
    public static String vulkanDriver(String era) {
        return vulkanDriver(era, SOC_UNKNOWN);
    }

    public static String vulkanDriver(String era, String soc) {
        String normalized = normalize(era);
        if (isMali(soc)) {
            // Mali：Vortek/Turnip 都不是"预设该替你定"的东西，留给设备和用户；
            // 这几档的活命组合是 OpenGL 侧的 VirGL（见 openGLDriver）。
            return "";
        }
        switch (normalized) {
            case CLASSIC:
            case RETRO:
                // Gladio 只有配 Vortek 才在 3D 游戏里不抢 GPU：Turnip + Gladio 实测黑屏只剩声音
                // （2026-12-13 圣安地列斯）。这条只影响 3D 档，2D / Ren'Py 上该组合正常。
                return VULKAN_VORTEK;
            case TENS:
            case MODERN:
                return VULKAN_TURNIP;
            default:
                return "";
        }
    }

    /** 强制使用的 OpenGL 驱动；空串表示不动用户的 OpenGL 驱动。 */
    public static String openGLDriver(String era) {
        return openGLDriver(era, SOC_UNKNOWN);
    }

    public static String openGLDriver(String era, String soc) {
        String normalized = normalize(era);
        boolean mali = isMali(soc);
        switch (normalized) {
            case TWO_D:
                // 2D 老游戏（DirectDraw）：两个家族都走 VirGL，cnc-ddraw 这条路径在它上面最稳。
                return OPENGL_VIRGL;
            case TWO_D_MODERN:
                // 2D 新游戏（Ren'Py）：Adreno 走 Gladio，Mali 仍只能 VirGL。
                // 2026-12-13 实机：《心跳文学部》在 VirGL 上是 GL 初始化时原生崩溃
                // （log 打完扩展列表进程就没了，没有 traceback），同一个容器只把 OpenGL
                // 换成 Gladio 就正常进到主菜单；当时 Vulkan 仍是 Turnip ——
                // 也就是旧黑名单拦下来的那个组合，2D 上完全没问题。
                return mali ? OPENGL_VIRGL : OPENGL_GLADIO;
            case CLASSIC:
            case RETRO:
                return mali ? OPENGL_VIRGL
                            : OPENGL_GLADIO;
            case TENS:
            case MODERN:
                // Adreno 上这两档走 Vulkan（DXVK/VKD3D），GL 驱动留空不动；
                // Mali 上只能强制 VirGL，进不进得去另说。
                return mali ? OPENGL_VIRGL : "";
            default:
                return "";
        }
    }

    /** 预设要换掉的 Direct3D 包装器；空字符串表示保持容器当前选择。 */
    public static String dxwrapper(String era) {
        return dxwrapper(era, SOC_UNKNOWN);
    }

    public static String dxwrapper(String era, String soc) {
        String normalized = normalize(era);
        switch (normalized) {
            case MODERN:
                // DXVK 根本不实现 D3D12，现代档只能 VKD3D。
                return "vkd3d";
            case TWO_D:
                // 老 2D（DirectDraw）不吃 Vulkan：少一层 DXVK 就少一类崩溃。
                return "wined3d";
            case TWO_D_MODERN:
                // 新 2D 不碰包装器：Ren'Py 自己只用 OpenGL，只有选了 ANGLE2 才走 D3D11，
                // 而 ANGLE 要的 DXGI 交换链由 DXVK 提供最好；强行改成 WineD3D 反而让
                // ANGLE 建出一个永远不刷新的黑窗口（2026-12-13 实机踩到）。
                return "";
            case CLASSIC:
            case RETRO:
                // Mali 上没有可用的 DXVK 后端，退回 WineD3D over VirGL。
                return isMali(soc) ? "wined3d" : "";
            default:
                return "";
        }
    }

    /** 预设要挂的 DirectDraw 包装器；只有 2D 档挂 cnc-ddraw。 */
    public static String ddrawWrapper(String era) {
        return ddrawWrapper(era, SOC_UNKNOWN);
    }

    public static String ddrawWrapper(String era, String soc) {
        // cnc-ddraw 是 DirectDraw 的 GDI/OpenGL/D3D9 重实现，专治老 2D 游戏的黑屏/花屏/卡顿。
        // 只挂"老 2D"（红警2、老 galgame 这类 DirectDraw 游戏）：
        // 新 2D（Ren'Py / 心跳文学部）走 SDL2 + OpenGL，根本不经过 DirectDraw，挂了纯属多一层。
        return TWO_D.equals(normalize(era)) ? "cnc-ddraw" : "";
    }

    /** 预设要钉的 DXVK 版本；空串表示不钉（用内置默认版本）。 */
    public static String dxvkVersion(String era) {
        return dxvkVersion(era, SOC_UNKNOWN);
    }

    public static String dxvkVersion(String era, String soc) {
        // 十年前（DX10/11）在 Adreno 上用 2.3.1：显存占用小、对老 GPU 更宽容；
        // Mali 上 DXVK 这条基本指望不上，不钉版本。
        return TENS.equals(normalize(era)) && !isMali(soc) ? LEGACY_PINNED_DXVK_VERSION : "";
    }

    /**
     * 预设不创建的 D3D8 转译（null = 不改容器的 D8VK 开关）。
     * 稳定模式（古董）一律关；2D 档关；流畅模式（怀旧）在 Adreno 上强制开，
     * 让两个模式有明确区别；Mali 的怀旧档走 WineD3D 仍然关。
     */
    public static Boolean d8vk(String era) {
        return d8vk(era, SOC_UNKNOWN);
    }

    public static Boolean d8vk(String era, String soc) {
        String normalized = normalize(era);
        if (CLASSIC.equals(normalized) || TWO_D.equals(normalized)
            || TWO_D_MODERN.equals(normalized)) return Boolean.FALSE;
        if (RETRO.equals(normalized)) {
            // 流畅模式：明确打开 D8VK，配合音频/亲和性保护复测 D8VK→Vulkan 路径。
            return isMali(soc) ? Boolean.FALSE : Boolean.TRUE;
        }
        return null;
    }

    /**
     * 这一档在这台设备上"注定跑不动"的提示，空串表示没话要说。
     * 目前只有 Mali 的现代档：DX12 需要 Vulkan 计算/描述符能力，Mali 上 VKD3D 基本起不来。
     */
    public static String warning(String era, String soc) {
        if (!isMali(soc)) return "";
        if (MODERN.equals(normalize(era))) {
            return "这台设备是 Mali GPU：DX12 游戏在手机上本来就指望不上，"
                + "已经强制改成 VirGL，能进桌面就算成功；想玩 3A 请用云游戏。";
        }
        if (TENS.equals(normalize(era))) {
            return "这台设备是 Mali GPU：DX10/11 游戏已经强制改成 VirGL，"
                + "能进游戏就算成功，不要指望流畅。";
        }
        return "";
    }

    /**
     * 预设会碰到的环境变量：只有 mesa_glthread（2D 档还包含 RENPY_*）。
     * 0.4.1 起 K9 那套 MESA_GL_VERSION_OVERRIDE / WINEESYNC=0 在 SM7250 上会让 GTA VC page fault，
     * 环境变量全部交给设备规则表，预设只碰容器配置。
     */
    public static String[] controlledKeys() {
        return new String[]{"mesa_glthread", "TU_OVERRIDE_HEAP_SIZE"};
    }

    /** 给日志/预览用的一行摘要（不含设备信息）。 */
    public static String summary(String era) {
        return summary(era, SOC_UNKNOWN);
    }

    /** 给日志/预览用的一行摘要：带上这台设备实际会用的驱动组合。 */
    public static String summary(String era, String soc) {
        String normalized = normalize(era);
        String drivers = driverSummary(normalized, soc);
        switch (normalized) {
            case CLASSIC:
                return "稳定模式（古董 DX7–DX8）：D8VK 关、显存 " + memoryLabel(normalized)
                    + "、800x600（可调）、XP（" + drivers + "）";
            case RETRO:
                return "流畅模式（怀旧 DX9）：D8VK 开、显存 " + memoryLabel(normalized)
                    + "、1024x768、XP（" + drivers + "）";
            case TWO_D:
                return "2D 老游戏：WineD3D + cnc-ddraw、显存 " + memoryLabel(normalized)
                    + "、1024x768、XP（" + drivers + "）";
            case TWO_D_MODERN:
                return "2D 新游戏（Ren'Py）：Ren'Py 优化、显存上限 " + memoryLabel(normalized)
                    + "、1920x1080、Win10（" + drivers + "）";
            case TENS:
                return "十年前：DX10/11、显存 " + memoryLabel(normalized) + "、1280x720、Win7（" + drivers + "）";
            case MODERN:
                return "现代游戏：DX12、VKD3D、显存上限 " + memoryLabel(normalized)
                    + "、1280x720、Win10（" + drivers + "）";
            default:
                return "自定义：不套预设";
        }
    }

    /**
     * 预设说明里追加的"这台设备实际会用哪套驱动"，直接贴在年代说明后面。
     * 空串表示自定义档，不需要多说。
     */
    public static String noteExtra(String era, String soc) {
        String normalized = normalize(era);
        if (!isPreset(normalized)) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("\n\n驱动组合（").append(isMali(soc) ? "Mali · 天玑/麒麟" : "Adreno · 骁龙")
          .append("）：").append(driverSummary(normalized, soc));
        if (isOldGameEra(normalized)) {
            sb.append("\nCPU：老游戏默认放宽到至少 4 个高性能核（设备适配页可关闭亲和性）。");
        }
        String warn = warning(normalized, soc);
        if (!warn.isEmpty()) sb.append("\n注意：").append(warn);
        return sb.toString();
    }

    /** "Vortek + Gladio" / "VirGL + WineD3D" 这种给人看的驱动组合。 */
    public static String driverSummary(String era, String soc) {
        String normalized = normalize(era);
        StringBuilder sb = new StringBuilder();
        for (String id : new String[]{vulkanDriver(normalized, soc), openGLDriver(normalized, soc),
                                      dxwrapper(normalized, soc)}) {
            if (id == null || id.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" + ");
            sb.append(displayName(id));
        }
        return sb.length() == 0 ? "保持你自己的驱动设置" : sb.toString();
    }

    /**
     * 把年代 × SoC 矩阵套到"当前驱动选择"上，得到该显示在界面上的新值。
     *
     * 预设会改的段才覆盖：Mali 的 Vulkan 留空 → 保留用户原来的 Vulkan；
     * 十年前/现代档的 OpenGL 留空 → 保留用户原来的 OpenGL。
     * 这样界面控件、写进容器的值、黑名单看到的值永远是同一个。
     */
    public static String applyDriverMatrix(String current, String era, String soc) {
        String[] parts = parseDriver(current);
        String vulkan = vulkanDriver(era, soc);
        String openGL = openGLDriver(era, soc);
        return (vulkan.isEmpty() ? parts[0] : vulkan) + "," + (openGL.isEmpty() ? parts[1] : openGL);
    }

    /** "turnip,gladio" → {"turnip","gladio"}；缺段补默认值。 */
    public static String[] parseDriver(String graphicsDriver) {
        String value = graphicsDriver == null ? "" : graphicsDriver.trim();
        String[] parts = value.split(",");
        String vulkan = parts.length > 0 && !parts[0].isEmpty() ? parts[0] : VULKAN_VORTEK;
        String openGL = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : OPENGL_GLADIO;
        return new String[]{vulkan, openGL};
    }

    /** 驱动标识 → 界面上的写法（大小写按各家官方写法）。 */
    public static String displayName(String driver) {
        if (driver == null) return "";
        switch (driver.toLowerCase(Locale.ENGLISH)) {
            case VULKAN_TURNIP: return "Turnip";
            case VULKAN_VORTEK: return "Vortek";
            case OPENGL_VIRGL: return "VirGL";
            case OPENGL_GLADIO: return "Gladio";
            case "zink": return "Zink";
            case "wined3d": return "WineD3D";
            case "vkd3d": return "VKD3D";
            case "dxvk": return "DXVK";
            case "none": return "None";
            default: return driver;
        }
    }
}
