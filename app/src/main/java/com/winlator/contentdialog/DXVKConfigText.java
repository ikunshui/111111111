package com.winlator.contentdialog;

import com.winlator.core.KeyValueSet;

/**
 * DXVK dxvk.conf 的纯文本生成器（不依赖 Android，DeviceProfileSelfTest 可直接验证）。
 *
 * 显存和帧率都必须同时写 dxgi/d3d9：老 D3D8/D3D9 游戏走 D3D9 的预算，
 * 只写 dxgi 两行不会生效；只写 d3d9 则 D3D11 侧又是另一套数字。
 */
public final class DXVKConfigText {
    private DXVKConfigText() {}

    public static String fromConfig(KeyValueSet config) {
        String content = "";

        String maxDeviceMemory = config.get("maxDeviceMemory");
        if (!maxDeviceMemory.isEmpty() && !maxDeviceMemory.equals("0")) {
            content += "dxgi.maxDeviceMemory = "+maxDeviceMemory+"\n";
            content += "dxgi.maxSharedMemory = "+maxDeviceMemory+"\n";
            content += "d3d9.maxDeviceMemory = "+maxDeviceMemory+"\n";
            content += "d3d11.maxDeviceMemory = "+maxDeviceMemory+"\n";
        }

        String framerate = config.get("framerate");
        if (!framerate.isEmpty() && !framerate.equals("0")) {
            content += "dxgi.maxFrameRate = "+framerate+"\n";
            content += "d3d9.maxFrameRate = "+framerate+"\n";
        }

        String customDevice = config.get("customDevice");
        if (customDevice.contains(":")) {
            String[] parts = customDevice.split(":");
            content += "dxgi.customDeviceId = "+parts[0]+"\n";
            content += "dxgi.customVendorId = "+parts[1]+"\n";

            content += "d3d9.customDeviceId = "+parts[0]+"\n";
            content += "d3d9.customVendorId = "+parts[1]+"\n";

            content += "dxgi.customDeviceDesc = \""+parts[2]+"\"\n";
            content += "d3d9.customDeviceDesc = \""+parts[2]+"\"\n";
        }

        content += "d3d11.constantBufferRangeCheck = \"True\"\n\n";

        content += "[GTA5.exe]\n";
        content += "dxgi.maxDeviceMemory = 512\n";
        content += "dxgi.maxSharedMemory = 512\n";
        return content;
    }
}
