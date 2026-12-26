package com.winlator.deviceprofile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 游戏预设：把"这类游戏在手机上要怎么跑"翻译成容器级配置。
 *
 * 负责驱动矩阵、显存 / 系统 / 分辨率、DirectDraw、DXVK 帧率上限以及少量兼容 env；
 * 其它设备优化仍由 assets/deviceprofile/rules.json 的设备规则补充。
 *
 * 2026-12 合并为 3 个核心预设 + 自定义：
 *   old3d  = 老 3D（DX7–DX9）
 *   2d     = 任何 2D（DirectDraw / Ren'Py）
 *   new3d  = 新 3D（DX10/11/12）
 * 旧 era id（dx8/dx9/2d-new/dx11/dx12）必须继续归一化到新预设，已有容器不破坏。
 *
 * D8VK 不再是预设的一部分：它是默认关闭的实验性高帧开关，由用户在新建/容器界面决定。
 * 30fps 只写 DXVK maxFrameRate，不再有 GLX swap 阻塞限速。
 *
 * 数据来源：用户 OPPO K9（Snapdragon 768G）容器 2 的实测配置，其它设备可能要按年代微调，
 * 所以这里的数值都留成常量，方便按机型覆盖。
 *
 * 纯 Java，不引用 R / android.*，可以直接进 DeviceProfileSelfTest。
 */
public final class GameEraPreset {
    /** 自定义：不套预设，完全按用户/设备规则走。 */
    public static final String CUSTOM = "";
    /** 老 3D：DX7–DX9。原 dx8 / dx9 两档合并到这里。 */
    public static final String OLD_3D = "old3d";
    /** 任何 2D：DirectDraw 与 Ren'Py 共用，原 2d / 2d-new 两档合并到这里。 */
    public static final String ANY_2D = "2d";
    /** 新 3D：DX10/11 + DX12。原 dx11 / dx12 两档合并到这里。 */
    public static final String NEW_3D = "new3d";

    /** 下拉框里的预设顺序，与值为空的自定义项分开维护。 */
    public static final String[] IDS = {OLD_3D, ANY_2D, NEW_3D};

    /** 老 3D 可选的锁帧值，只通过 DXVK maxFrameRate 生效。 */
    public static final int OLD_3D_FRAME_RATE = 30;
    /** 新建容器的 D8VK 默认值：实验性开关默认关闭。 */
    public static final boolean DEFAULT_D8VK_ENABLED = false;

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

    /** 老 3D / 任何 2D：显存 1GB。 */
    public static final int CAP_OLD_3D_MB = 1024;
    /** 新 3D：不压 1GB，保留 4GB 天花板防止无限申请。 */
    public static final int CAP_NEW_3D_MB = 4096;
    /** 兼容旧名：老 3D 档的显存上限。 */
    public static final int COMPAT_MAX_DEVICE_MEMORY_MB = CAP_OLD_3D_MB;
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
            case OLD_3D:
            case ANY_2D: return CAP_OLD_3D_MB;
            case NEW_3D: return CAP_NEW_3D_MB;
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
    /** 老 3D 档固定使用的 DXVK。 */
    public static final String OLD_3D_DXVK_VERSION = "1.10.3";
    /** 旧版本强加过的显存上限。 */
    public static final String LEGACY_MAX_DEVICE_MEMORY_MB = "1024";
    /** 旧版本强挂的 DirectDraw 包装器。 */
    public static final String LEGACY_DDRAW_WRAPPER = "cnc-ddraw";

    /** 预设会写入 Turnip graphicsDriverConfig 的键。 */
    private static final String[] TURNIP_KEYS = {"maxDeviceMemory"};

    private GameEraPreset() {}

    /** 空 / 未知值统一落到 CUSTOM，调用方不用再判 null。 */
    public static String normalize(String era) {
        if (era == null) return CUSTOM;
        String value = era.trim().toLowerCase(Locale.ENGLISH);
        for (String id : IDS) if (id.equals(value)) return id;
        switch (value) {
            // 兼容旧容器 / 旧快捷方式里的 era id。
            case "dx8":
            case "dx9":
            case "classic":
            case "retro":
                return OLD_3D;
            case "2d-new":
                return ANY_2D;
            case "dx10":
            case "dx11":
            case "dx12":
            case "tens":
            case "modern":
                return NEW_3D;
            default:
                return CUSTOM;
        }
    }

    public static boolean isPreset(String era) {
        return !normalize(era).equals(CUSTOM);
    }

    /** 老 3D 与任何 2D 都关闭 Mesa GL 多线程。 */
    public static boolean needsGlThreadDisabled(String era) {
        String normalized = normalize(era);
        return OLD_3D.equals(normalized) || ANY_2D.equals(normalized);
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
        if (OLD_3D.equals(normalized)) keys.add("framerate");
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
            case OLD_3D:
                return "winxp";
            case ANY_2D:
                return "win7";
            case NEW_3D:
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
            case OLD_3D:
                return "800x600";
            case ANY_2D:
                return "1024x768";
            case NEW_3D:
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
        if (OLD_3D.equals(normalized) && lockFrameRate) {
            // 只走 DXVK 的 dxgi/d3d9.maxFrameRate；不再有 GLX swap 阻塞限速。
            config.put("framerate", String.valueOf(OLD_3D_FRAME_RATE));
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
        if (needsGlThreadDisabled(normalized)) {
            // 老 3D / 2D 在 GL 多线程渲染下容易死锁：强制关掉 glthread。
            env.put("mesa_glthread", "false");
        }
        if (OLD_3D.equals(normalized) || ANY_2D.equals(normalized)) {
            // Turnip 的兼容开关由预设统一注入；老 3D / 2D 的设备规则也保留。
            env.put("TU_DEBUG", "noconform");
        }
        if (ANY_2D.equals(normalized)) {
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
     * 需要从容器环境变量里删掉的键（"现代变量"）：老 3D / 2D 档删。
     * mesa_glthread 不在这里：它由 envVars() 直接改成 false，保留这个键更好排查。
     */
    public static String[] envVarsToRemove(String era) {
        String normalized = normalize(era);
        if (!OLD_3D.equals(normalized) && !ANY_2D.equals(normalized)) return new String[0];
        return new String[]{"ZINK_DESCRIPTORS", "ZINK_DEBUG"};
    }

    // ===================== 年代 × SoC 驱动矩阵 =====================
    //
    // 同一个年代在 Adreno 和 Mali 上要用完全不同的驱动组合，这是 2026-12-13 实机穷举出来的：
    //
    // | 预设        | Adreno（骁龙）                          | Mali（天玑/麒麟）        |
    // |-------------|-----------------------------------------|--------------------------|
    // | 老 3D       | Vortek + Gladio + DXVK 1.10.3           | VirGL + WineD3D          |
    // | 任何 2D     | Vortek + Gladio + DXVK + cnc-ddraw      | VirGL + WineD3D + cnc-ddraw |
    // | 新 3D       | Turnip + DXVK 2.3.1 + VKD3D             | VirGL + WineD3D          |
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
            case OLD_3D:
            case ANY_2D:
                return VULKAN_VORTEK;
            case NEW_3D:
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
            case OLD_3D:
            case ANY_2D:
                return mali ? OPENGL_VIRGL : OPENGL_GLADIO;
            case NEW_3D:
                // Adreno 走 Turnip + DXVK/VKD3D，OpenGL 保持默认；Mali 只能 VirGL。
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
        if (!isPreset(normalized)) return "";
        // Mali 没有可用的 DXVK 后端，统一退回 WineD3D；Adreno 上新 3D / 老 3D
        // 明确使用 DXVK，2D 档保留用户/容器现有包装器（Ren'Py 的 ANGLE2 也需要 DXVK）。
        if (isMali(soc)) return "wined3d";
        switch (normalized) {
            case OLD_3D:
            case NEW_3D:
                return "dxvk";
            case ANY_2D:
                return "";
            default:
                return "";
        }
    }

    /** 预设要挂的 DirectDraw 包装器；只有 2D 档挂 cnc-ddraw。 */
    public static String ddrawWrapper(String era) {
        return ddrawWrapper(era, SOC_UNKNOWN);
    }

    public static String ddrawWrapper(String era, String soc) {
        // 任何 2D 都统一挂 cnc-ddraw；DirectDraw 游戏靠它，Ren'Py/OpenGL 游戏不经过它也无害。
        return ANY_2D.equals(normalize(era)) ? "cnc-ddraw" : "";
    }

    /** 预设要钉的 DXVK 版本；空串表示不钉（用内置默认版本）。 */
    public static String dxvkVersion(String era) {
        return dxvkVersion(era, SOC_UNKNOWN);
    }

    public static String dxvkVersion(String era, String soc) {
        String normalized = normalize(era);
        if (isMali(soc)) return "";
        if (OLD_3D.equals(normalized)) return OLD_3D_DXVK_VERSION;
        if (NEW_3D.equals(normalized)) return LEGACY_PINNED_DXVK_VERSION;
        return "";
    }

    /**
     * 这一档在这台设备上"注定跑不动"的提示，空串表示没话要说。
     * 目前只有 Mali 的新 3D（DX10/11/12）档：VirGL 只能求能进，DX12 建议云游戏。
     */
    public static String warning(String era, String soc) {
        if (!isMali(soc)) return "";
        if (NEW_3D.equals(normalize(era))) {
            return "这台设备是 Mali GPU：DX10/11/12 已强制改成 VirGL，"
                + "能进游戏就算成功，不要指望流畅；DX12 请用云游戏。";
        }
        return "";
    }

    /**
     * 预设会碰到的环境变量：只有 mesa_glthread（2D 档还包含 RENPY_*）。
     * 0.4.1 起 K9 那套 MESA_GL_VERSION_OVERRIDE / WINEESYNC=0 在 SM7250 上会让 GTA VC page fault，
     * 环境变量全部交给设备规则表，预设只碰容器配置。
     */
    public static String[] controlledKeys() {
        return new String[]{"mesa_glthread", "TU_OVERRIDE_HEAP_SIZE", "TU_DEBUG",
            "RENPY_LESS_MEMORY", "RENPY_GL_VSYNC", "RENPY_DISABLE_JOYSTICK"};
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
            case OLD_3D:
                return "老3D游戏：DX7–DX9、D8VK 默认关、显存 " + memoryLabel(normalized)
                    + "、800x600、XP（" + drivers + "）";
            case ANY_2D:
                return "任何2D游戏：cnc-ddraw、显存 " + memoryLabel(normalized)
                    + "、1024x768、Win7（" + drivers + "）";
            case NEW_3D:
                return "新3D游戏：DX10/11 + VKD3D DX12、显存 " + memoryLabel(normalized)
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
        sb.append("\nCPU：自动选 4 个性能核；2/4 核或同构全核，纯小核/≤2 核全核硬跑；"
            + "native 和 WoW64 同步（设备适配页可关闭亲和性）。");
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
