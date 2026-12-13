package com.winlator.container;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

import com.winlator.contentdialog.TurnipConfigDialog;
import com.winlator.contentdialog.VirGLConfigDialog;
import com.winlator.contentdialog.VortekConfigDialog;
import com.winlator.core.KeyValueSet;
import com.winlator.core.StringUtils;
import com.winlator.widget.TaggedSelectionBox;

public class GraphicsDriverPicker {
    /**
     * 合法 Vulkan 驱动枚举（与 GraphicsDrivers 常量一致，别在这里手写字符串）。
     * NONE = 显式关掉 Vulkan，只走 OpenGL：Mali/麒麟这类建 VkInstance 就崩的机器用它保命。
     */
    public static final String[] VULKAN_DRIVERS = {GraphicsDrivers.TURNIP, GraphicsDrivers.VORTEK, GraphicsDrivers.NONE};
    /** 合法 OpenGL 驱动枚举；VirGL 是 Mali 上唯一能出图的路径。 */
    public static final String[] OPENGL_DRIVERS = {GraphicsDrivers.ZINK, GraphicsDrivers.VIRGL, GraphicsDrivers.GLADIO};

    private final LinearLayout container;

    public GraphicsDriverPicker(LinearLayout container, String selectedGraphicsDriver, String graphicsDriverConfig) {
        this.container = container;
        final Context context = container.getContext();
        container.removeAllViews();
        String[] identifiers = GraphicsDrivers.parseIdentifiers(selectedGraphicsDriver);
        KeyValueSet[] configs = GraphicsDrivers.parseConfigs(selectedGraphicsDriver, graphicsDriverConfig);

        final String[] apiNames = {"Vulkan", "OpenGL"};
        for (int i = 0; i < apiNames.length; i++) {
            final TaggedSelectionBox taggedSelectionBox = new TaggedSelectionBox(context);
            taggedSelectionBox.setLabel(apiNames[i]);
            taggedSelectionBox.setItems(GraphicsDrivers.getItems(apiNames[i]));
            taggedSelectionBox.setSelectedItem(GraphicsDrivers.getName(identifiers[i]));
            taggedSelectionBox.setTag(configs[i].toString());
            taggedSelectionBox.setOnButtonClickListener(() -> {
                final String graphicsDriver = StringUtils.parseIdentifier(taggedSelectionBox.getSelectedItem());
                showGraphicsDriverConfigDialog(graphicsDriver, taggedSelectionBox);
            });
            container.addView(taggedSelectionBox);
        }
    }

    public String getGraphicsDriver() {
        return readGraphicsDriver(container);
    }

    /** 不建实例也能读：年代预设/黑名单要在现有布局上同步驱动选择。 */
    public static String readGraphicsDriver(LinearLayout container) {
        if (container == null) return "";
        StringBuilder graphicsDriver = new StringBuilder();
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (!(child instanceof TaggedSelectionBox)) continue;
            if (graphicsDriver.length() > 0) graphicsDriver.append(',');
            graphicsDriver.append(StringUtils.parseIdentifier(
                ((TaggedSelectionBox)child).getSelectedItem()));
        }
        return graphicsDriver.toString();
    }

    /**
     * 回填驱动选择（"自动更改"按钮用）。
     * 只改下拉框显示，不动配置：用户要能看见控件真的变了再点保存。
     */
    public void setGraphicsDriver(String graphicsDriver) {
        setGraphicsDriver(container, graphicsDriver);
    }

    /** 不建实例也能写：把 "vulkan,opengl" 直接拨到现有控件的下拉框上。 */
    public static void setGraphicsDriver(LinearLayout container, String graphicsDriver) {
        if (container == null) return;
        String[] identifiers = GraphicsDrivers.parseIdentifiers(graphicsDriver);
        int index = 0;
        for (int i = 0; i < container.getChildCount() && index < identifiers.length; i++) {
            View child = container.getChildAt(i);
            if (!(child instanceof TaggedSelectionBox)) continue;
            ((TaggedSelectionBox) child).setSelectedItem(GraphicsDrivers.getName(identifiers[index++]));
        }
    }

    public String getGraphicsDriverConfig() {
        StringBuilder graphicsDriverConfig = new StringBuilder();
        for (int i = 0; i < container.getChildCount(); i++) {
            TaggedSelectionBox taggedSelectionBox = (TaggedSelectionBox)container.getChildAt(i);
            if (graphicsDriverConfig.length() > 0) graphicsDriverConfig.append('|');
            graphicsDriverConfig.append(taggedSelectionBox.getTag().toString());
        }
        return graphicsDriverConfig.toString();
    }

    /**
     * 回填驱动配置（年代预设写入显存上限后用）。
     *
     * 不刷新这一步的话，预设已经把 1GB 写进容器的 graphicsDriverConfig，
     * 但页面里 TaggedSelectionBox 的 tag 还是旧值 —— 用户点开 Turnip 配置
     * 仍然看到"0 (No limit)"，会以为预设根本没生效（2026-12-13 OPPO 实机就是这个问题）。
     */
    public void setGraphicsDriverConfig(String graphicsDriverConfig) {
        KeyValueSet[] configs = GraphicsDrivers.parseConfigs(getGraphicsDriver(), graphicsDriverConfig);
        for (int i = 0; i < container.getChildCount() && i < configs.length; i++) {
            View child = container.getChildAt(i);
            if (!(child instanceof TaggedSelectionBox)) continue;
            ((TaggedSelectionBox) child).setTag(configs[i].toString());
        }
    }

    private static void showGraphicsDriverConfigDialog(String graphicsDriver, View anchor) {
        switch (graphicsDriver) {
            case GraphicsDrivers.TURNIP:
                (new TurnipConfigDialog(anchor)).show();
                break;
            case GraphicsDrivers.VORTEK:
                (new VortekConfigDialog(anchor)).show();
                break;
            case GraphicsDrivers.VIRGL:
                (new VirGLConfigDialog(anchor)).show();
                break;
            case GraphicsDrivers.ZINK:
            case GraphicsDrivers.GLADIO:
                // 这两个驱动目前没有可配项，仓库里也没有对应对话框。
                // 保留显式分支，枚举补全后新驱动漏掉时会在这里露出来。
                break;
        }
    }

    /** 是否是合法的 Vulkan 驱动标识。 */
    public static boolean isValidVulkanDriver(String identifier) {
        if (identifier == null) return false;
        for (String driver : VULKAN_DRIVERS) if (driver.equals(identifier)) return true;
        return false;
    }

    /** 是否是合法的 OpenGL 驱动标识。 */
    public static boolean isValidOpenGLDriver(String identifier) {
        if (identifier == null) return false;
        for (String driver : OPENGL_DRIVERS) if (driver.equals(identifier)) return true;
        return false;
    }

    /** 是否是任一合法驱动标识。 */
    public static boolean isValidIdentifier(String identifier) {
        return isValidVulkanDriver(identifier) || isValidOpenGLDriver(identifier);
    }

    /**
     * 校验 "vulkan,opengl" 复合值：两段都必须合法且顺序正确。
     * 顺序写反（如 virgl,vortek）启动器会静默退回默认驱动，规则表那边同样按非法处理
     * （RuleSet.isValidGraphicsDriverValue 保留了一份不依赖 Android 的副本）。
     */
    public static boolean isValidCombination(String graphicsDriver) {
        if (graphicsDriver == null) return false;
        String[] parts = graphicsDriver.split(",", -1);
        if (parts.length != 2) return false;
        return isValidVulkanDriver(parts[0].trim()) && isValidOpenGLDriver(parts[1].trim());
    }

    /** 把任意写法规范成 "vulkan,opengl"；非法值退回启动器默认组合。 */
    public static String normalize(String graphicsDriver) {
        if (!isValidCombination(graphicsDriver)) return null;
        String[] parts = graphicsDriver.split(",", -1);
        return parts[0].trim() + "," + parts[1].trim();
    }

    /**
     * Mali（无 Turnip）的推荐组合：Vulkan 段保持 Vortek 包装，OpenGL 段走 VirGL。
     * 规则表 gpu.mali.force_virgl 写的也是这个值。
     */
    public static String defaultForMali() {
        return GraphicsDrivers.VORTEK + "," + GraphicsDrivers.VIRGL;
    }
}
