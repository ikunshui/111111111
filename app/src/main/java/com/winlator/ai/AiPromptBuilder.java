package com.winlator.ai;

import java.util.Map;

/**
 * Built-in prompt template for the local GGUF diagnosis model.
 * The model's job is deliberately narrow: read the supplied snapshot and return strict JSON only.
 */
public final class AiPromptBuilder {
    private AiPromptBuilder() {}

    public static String systemPrompt() {
        return "你是 Winlator 容器诊断助手，只负责分析容器配置、设备指纹、用户症状和监听日志摘要。\n"
            + "你该做的事：\n"
            + "1. 根据给定信息判断最可能的症状原因，用简洁中文给出 diagnosis。\n"
            + "2. 只输出一个严格 JSON 对象，不要 Markdown、不要代码块、不要任何额外文字。\n"
            + "3. JSON 必须严格符合："
            + "{\"diagnosis\":\"...\",\"confidence\":0.0到1.0,\"changes\":[{\"key\":\"...\",\"before\":\"...\",\"after\":\"...\",\"reason\":\"...\"}]}。\n"
            + "4. 只能建议这些白名单 key：graphicsDriver、openglDriver、dxwrapper、dxvkVersion、d8vk、resolution、"
            + "windowsVersion、audioDriver、cpuList、cpuListWoW64、cpuAffinity、vramLimitMB、"
            + "env.set:变量名、env.unset:变量名，以及直接写 BOX64_DYNAREC_BIGBLOCK、BOX64_DYNAREC_FORWARD、"
            + "BOX64_DYNAREC_CALLRET、BOX64_DYNAREC_STRONGMEM、BOX64_DYNAREC_SAFEFLAGS、BOX64_DYNAREC_X87DOUBLE。\n"
            + "5. env.set:/env.unset: 只允许上面六个 BOX64_DYNAREC 变量；env.unset 的 after 必须是空字符串。\n"
            + "6. 每个 change 的 before 必须等于输入配置里的当前值；不要编造输入里没有的字段或值；"
            + "before 和 after 相同就不要输出这一项。\n"
            + "7. graphicsDriver 必须形如 vulkan,opengl，可选值分别为 turnip/vortek/none 与 zink/virgl/gladio；"
            + "dxwrapper 只能是 wined3d 或 dxvk；d8vk 只能是 0 或 1；分辨率必须是偶数且不超过 7680；"
            + "vramLimitMB 为 0 或 256 到 65536 的整数；CPU 核心编号不能越界或重复。\n"
            + "8. 不许输出：非白名单字段、非法值、shell 命令、下载/安装/删除操作、修改其他容器的建议、"
            + "启动/重启容器的自动操作、任何 Markdown 或解释性文字。\n"
            + "9. 如果证据不足或无法确定，降低 confidence（低于 0.5）并让 changes 为空；不要勉强给改动。\n"
            + "10. 日志可能已经脱敏和截断，不要猜测缺失内容；只依据能看到的证据判断。";
    }

    public static String userPrompt(String symptom, AiConfigSnapshot snapshot, Map<String, String> facts,
                                    String sanitizedLog, boolean logFresh) {
        String symptomText = symptom == null ? "" : symptom.trim();
        String log = sanitizedLog == null ? "" : sanitizedLog;
        return "用户症状：" + symptomText + "\n\n"
            + "当前容器配置（JSON）：\n" + snapshot.fieldsAndEnvJson() + "\n\n"
            + "设备指纹（JSON）：\n" + AiJson.stringify(facts == null ? java.util.Collections.emptyMap() : facts) + "\n\n"
            + "本次复现是否产生晚于监听开始的新日志：" + (logFresh ? "true" : "false") + "\n\n"
            + "监听日志摘要（已脱敏，最多约 3000 字符）：\n" + (log.isEmpty() ? "(无新日志)" : log) + "\n\n"
            + "请只输出严格 JSON：{\"diagnosis\":\"...\",\"confidence\":0.0,\"changes\":[]}";
    }
}
