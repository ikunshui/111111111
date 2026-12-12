package com.winlator.core;

import com.winlator.container.GraphicsDrivers;

import java.util.Locale;

public abstract class DefaultVersion {
    public static final String BOX64 = "0.4.4";
    public static final String TURNIP = "26.2.0";
    public static final String VORTEK = "2.1";
    public static final String ZINK = "22.2.5";
    public static final String VIRGL = "23.1.9";
    public static final String GLADIO = "1.1";
    public static final String D7VK = "1.11";
    public static final String D8VK = "1.0";
    public static final String VKD3D = "2.14.1";
    public static final String WINED3D = WineInfo.MAIN_WINE_VERSION;
    public static final String CNC_DDRAW = "6.6";
    public static final String SOUNDFONT = "SONiVOX-EAS-GM-Wavetable";
    public static final String MINOR_DXVK = "1.10.3";
    /** 2011-2016 的 DX11 游戏在 2.4.1 上有编译卡死，钉住 2.3.1（内置在 assets/dxwrapper）。 */
    public static final String DXVK_231 = "2.3.1";
    public static final String MAJOR_DXVK = "2.4.1";

    public static String DXVK() {
        return DXVK(null);
    }

    /**
     * 默认 DXVK 版本。
     *
     * **绝不在这里探测 Vulkan 版本**：vkGetApiVersion() 是 native 建 VkInstance，
     * 在 Mali（麒麟 710A / Mali-G51 实测）上直接 SIGSEGV，且这个函数会被 UI 线程调用，
     * 一崩就是整个进程消失。需要按设备判断时用 GPUHelper.defaultDxvkVersion(context, driver)，
     * 那条路径对 Mali 已经短路了。
     */
    public static String DXVK(String vulkanDriver) {
        // 探测只在"确认驱动不是 Mali"时发生：vkGetApiVersion() 是 native 建 VkInstance，
        // 在 Mali（麒麟 710A / Mali-G51 实测）上直接 SIGSEGV，而这个函数会被 UI 线程调用，
        // 一崩就是整个进程消失。GPUHelper 读到 renderer 后会把开关拨对。
        int vkApiVersion = 0;
        if (vulkanDriver != null && vulkanDriver.equals(GraphicsDrivers.VORTEK)
            && GPUHelper.isVulkanProbeSafe()) {
            vkApiVersion = GPUHelper.vkGetApiVersion();
        }
        return vulkanDriver == null || vulkanDriver.equals(GraphicsDrivers.TURNIP)
            || vkApiVersion >= GPUHelper.vkMakeVersion(1, 3, 0) ? MAJOR_DXVK : MINOR_DXVK;
    }

    public static String valueOf(String name) {
        switch (name.toUpperCase(Locale.ENGLISH)) {
            case "BOX64": return BOX64;
            case "TURNIP": return TURNIP;
            case "VORTEK": return VORTEK;
            case "ZINK": return ZINK;
            case "VIRGL": return VIRGL;
            case "GLADIO": return GLADIO;
            case "D7VK": return D7VK;
            case "D8VK": return D8VK;
            case "VKD3D": return VKD3D;
            case "WINED3D": return WINED3D;
            case "CNC_DDRAW": return CNC_DDRAW;
            case "SOUNDFONT": return SOUNDFONT;
            default: return "0.0";
        }
    }
}