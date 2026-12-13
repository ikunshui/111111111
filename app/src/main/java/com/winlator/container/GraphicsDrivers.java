package com.winlator.container;

import android.content.Context;

import com.winlator.core.GPUHelper;
import com.winlator.core.KeyValueSet;

public abstract class GraphicsDrivers {
    public static final String TURNIP = "turnip";
    public static final String VORTEK = "vortek";
    public static final String ZINK = "zink";
    public static final String VIRGL = "virgl";
    public static final String GLADIO = "gladio";
    /**
     * "不用 Vulkan"：显式关掉 Vulkan 驱动，只走 OpenGL。
     * 给 Mali/麒麟这类"Vulkan 一建 instance 就 SIGSEGV"的机器留的逃生口：
     * 不加载 Vortek 就不会有原生崩溃，桌面能起来（D3D 退回 wined3d over OpenGL）。
     */
    public static final String NONE = "none";
    public static final String DEFAULT_VULKAN_DRIVER = VORTEK;
    public static final String DEFAULT_OPENGL_DRIVER = GLADIO;

    public static String getName(String identifier) {
        switch (identifier) {
            case TURNIP: return "Turnip";
            case VORTEK: return "Vortek";
            case ZINK: return "Zink";
            case VIRGL: return "VirGL";
            case GLADIO: return "Gladio";
            case NONE: return "None (只开 OpenGL)";
            default: return "None";
        }
    }

    /**
     * 只替换 OpenGL 驱动，保留 Vulkan 驱动（以及 Vulkan 驱动自己的配置）。
     * 老游戏强制 Zink 时用：Turnip 的 TU_OVERRIDE_HEAP_SIZE 等设置不能丢。
     */
    public static String replaceOpenGLDriver(String graphicsDriver, String openGLDriver) {
        String[] identifiers = parseIdentifiers(graphicsDriver);
        return identifiers[0] + "," + openGLDriver;
    }

    /**
     * 只替换 Vulkan 驱动，保留 OpenGL 驱动。
     * 年代 × SoC 矩阵里 Adreno 的怀旧档要用 Vortek、十年前/现代档要用 Turnip。
     */
    public static String replaceVulkanDriver(String graphicsDriver, String vulkanDriver) {
        String[] identifiers = parseIdentifiers(graphicsDriver);
        return vulkanDriver + "," + identifiers[1];
    }

    public static boolean isVulkanDriver(String identifier) {
        return identifier != null && (identifier.equals(TURNIP) || identifier.equals(VORTEK) || identifier.equals(NONE));
    }

    /** 显式关闭 Vulkan（不加载任何 Vulkan 驱动，也不会去建 VkInstance）。 */
    public static boolean isVulkanDisabled(String identifier) {
        return NONE.equals(identifier);
    }

    public static boolean isOpenGLDriver(String identifier) {
        return identifier != null && (identifier.equals(ZINK) || identifier.equals(VIRGL) || identifier.equals(GLADIO));
    }

    public static String[] getItems(String apiName) {
        if (apiName.equalsIgnoreCase("VULKAN")) {
            return new String[]{getName(TURNIP), getName(VORTEK), getName(NONE)};
        }
        else if (apiName.equalsIgnoreCase("OPENGL")) {
            return new String[]{getName(ZINK), getName(VIRGL), getName(GLADIO)};
        }
        else return new String[0];
    }

    public static String[] parseIdentifiers(String graphicsDriver) {
        if (graphicsDriver == null || graphicsDriver.isEmpty()) return new String[]{DEFAULT_VULKAN_DRIVER, DEFAULT_OPENGL_DRIVER};
        if (graphicsDriver.contains(",")) {
            return graphicsDriver.split(",");
        }
        else {
            if (isVulkanDriver(graphicsDriver)) {
                return new String[]{graphicsDriver, DEFAULT_OPENGL_DRIVER};
            }
            else if (isOpenGLDriver(graphicsDriver)) {
                return new String[]{DEFAULT_VULKAN_DRIVER, graphicsDriver};
            }
            else return new String[]{DEFAULT_VULKAN_DRIVER, DEFAULT_OPENGL_DRIVER};
        }
    }

    public static KeyValueSet[] parseConfigs(String graphicsDriver, String graphicsDriverConfig) {
        if (graphicsDriverConfig == null || graphicsDriverConfig.isEmpty()) return new KeyValueSet[]{new KeyValueSet(), new KeyValueSet()};
        int separator = graphicsDriverConfig.indexOf("|");
        if (separator != -1) {
            String first = graphicsDriverConfig.substring(0, separator);
            String second = graphicsDriverConfig.substring(separator + 1);
            return new KeyValueSet[]{new KeyValueSet(first), new KeyValueSet(second)};
        }
        else {
            if (isVulkanDriver(graphicsDriver)) {
                return new KeyValueSet[]{new KeyValueSet(graphicsDriverConfig), new KeyValueSet()};
            }
            else if (isOpenGLDriver(graphicsDriver)) {
                return new KeyValueSet[]{new KeyValueSet(), new KeyValueSet(graphicsDriverConfig)};
            }
            else return new KeyValueSet[]{new KeyValueSet(), new KeyValueSet()};
        }
    }

    public static String getDefaultDriver(Context context) {
        return GPUHelper.getAdrenoModelId(context) > 0 ? GraphicsDrivers.TURNIP+","+GraphicsDrivers.DEFAULT_OPENGL_DRIVER : GraphicsDrivers.VORTEK+","+GraphicsDrivers.DEFAULT_OPENGL_DRIVER;
    }
}
