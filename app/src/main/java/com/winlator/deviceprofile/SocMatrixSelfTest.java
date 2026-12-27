package com.winlator.deviceprofile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SocMatrix 的纯 Java 自检。不依赖 JUnit / Android / 文件 IO，直接用 System.out。
 * 每个失败项打印 FAIL 信息，最后打印 RESULT passed=X failed=Y；有失败时退出码 1。
 */
public final class SocMatrixSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        int failures = runSuite();
        System.out.println("RESULT passed=" + passed + " failed=" + failures);
        if (failures > 0) System.exit(1);
    }

    /** 供统一自检入口调用：重置计数、跑完整矩阵，返回失败数。 */
    static int runSuite() {
        passed = 0;
        failed = 0;
        gpuRouteTests();
        qualcommTests();
        mediatekTests();
        kirinTests();
        exynosTests();
        tensorTests();
        unisocTests();
        vendorPriorityTests();
        ramFallbackTests();
        labelTests();
        return failed;
    }

    static int passedCount() {
        return passed;
    }

    private static void gpuRouteTests() {
        expectGpu("GPU adreno renderer", "Adreno (TM) 740", "Qualcomm", "SM8650", "kalama",
            SocMatrix.GPU_ADRENO);
        expectGpu("GPU qcom vendor", "", "qcom", "", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU SDM888", "", "", "SDM888", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU MSM8998", "", "", "MSM8998", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU chinese snapdragon", "", "", "骁龙870", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU adreno wins over mali", "Adreno 740", "ARM", "Exynos 2200", "Mali-G78",
            SocMatrix.GPU_ADRENO);
        expectGpu("GPU soc sm wins over mali renderer", "Mali-G78", "", "SM8650", "",
            SocMatrix.GPU_ADRENO);
        expectGpu("GPU mali", "", "", "Mali-G78", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU immortalis", "Immortalis-G715", "", "", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU arm vendor", "", "ARM", "", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU mediatek", "", "", "MediaTek Dimensity 7200", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU mt code", "", "", "MT6983", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU chinese dimensity", "", "", "天玑9200", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU kirin", "", "", "Kirin 9000", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU hi6250", "", "", "hi6250", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU exynos", "", "", "Exynos 2200", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU s5e code", "", "", "s5e9925", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU tensor", "Google Tensor G3", "Google", "", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU unisoc", "", "", "Unisoc T9100", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU spreadtrum", "", "", "Spreadtrum SC9863A", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU Txxx", "", "", "T618", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU SM8xxx shorthand", "", "", "SM8xxx", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU bare SM token", "", "", "SM", "", SocMatrix.GPU_ADRENO);
        expectGpu("GPU powervr", "PowerVR Rogue GE8320", "", "", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU T618 is not T9100 family T1 signal", "", "", "T618", "",
            SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU all empty", "", "", "", "", SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU gibberish", "unknown", "unknown", "unknown", "unknown",
            SocMatrix.GPU_NON_ADRENO);
        expectGpu("GPU samsung board SM-G991B not adreno", "Mali-G78", "", "Exynos 2200",
            "SM-G991B", SocMatrix.GPU_NON_ADRENO);

        DeviceFingerprint fp = facts("Adreno (TM) 740", "Qualcomm", "SM8650", "kalama", "8000");
        check("GPU fingerprint overload", SocMatrix.GPU_ADRENO.equals(SocMatrix.gpuRoute(fp)));
        check("GPU fingerprint null safe",
            SocMatrix.GPU_NON_ADRENO.equals(SocMatrix.gpuRoute((DeviceFingerprint) null)));
    }

    private static void qualcommTests() {
        // T1
        expectT1("QCOM Snapdragon 8 Elite", "Snapdragon 8 Elite");
        expectT1("QCOM Snapdragon 8 Gen 3", "Snapdragon 8 Gen 3");
        expectT1("QCOM Snapdragon 8+ Gen 1", "Snapdragon 8+ Gen 1");
        expectT1("QCOM Snapdragon 888", "Snapdragon 888");
        expectT1("QCOM Snapdragon 870", "Snapdragon 870");
        expectT1("QCOM Snapdragon 865", "Snapdragon 865");
        expectT1("QCOM SM8650", "SM8650");
        expectT1("QCOM SM8550", "SM8550");
        expectT1("QCOM SM8450", "SM8450");
        expectT1("QCOM SM8350", "SM8350");
        expectT1("QCOM Snapdragon 855", "Snapdragon 855");
        expectT1("QCOM Snapdragon 845", "Snapdragon 845");
        expectT1("QCOM Snapdragon 835", "Snapdragon 835");
        expectT1("QCOM SM8xxx shorthand", "SM8xxx");

        // T2，包含容易与 T1 通用 SM8 规则重叠的 8s Gen 系列
        expectT2("QCOM Snapdragon 8s Gen 3", "Snapdragon 8s Gen 3");
        expectT2("QCOM SM8635 is T2 not T1", "SM8635");
        expectT2("QCOM SM8735 is T2 not T1", "SM8735");
        expectT2("QCOM SM7475", "SM7475");
        expectT2("QCOM SM7675", "SM7675");
        expectT2("QCOM SM7325", "SM7325");
        expectT2("QCOM Snapdragon 7+ Gen 2", "Snapdragon 7+ Gen 2");
        expectT2("QCOM Snapdragon 7 Gen 3", "Snapdragon 7 Gen 3");
        expectT2("QCOM Snapdragon 778G", "Snapdragon 778G");
        expectT2("QCOM Snapdragon 768G", "Snapdragon 768G");
        expectT2("QCOM Snapdragon 780G", "Snapdragon 780G");
        expectT2("QCOM Snapdragon 782G", "Snapdragon 782G");
        expectT2("QCOM SM7150", "SM7150");
        expectT2("QCOM SM7xxx shorthand", "SM7xxx");

        // T3
        expectT3("QCOM Snapdragon 6 Gen 1", "Snapdragon 6 Gen 1");
        expectT3("QCOM Snapdragon 4 Gen 2", "Snapdragon 4 Gen 2");
        expectT3("QCOM Snapdragon 695", "Snapdragon 695");
        expectT3("QCOM Snapdragon 680", "Snapdragon 680");
        expectT3("QCOM Snapdragon 660", "Snapdragon 660");
        expectT3("QCOM Snapdragon 600", "Snapdragon 600");
        expectT3("QCOM Snapdragon 480", "Snapdragon 480");
        expectT3("QCOM Snapdragon 460", "Snapdragon 460");
        expectT3("QCOM Snapdragon 400", "Snapdragon 400");
        expectT3("QCOM Snapdragon 215", "Snapdragon 215");
        expectT3("QCOM Snapdragon 200", "Snapdragon 200");
        expectT3("QCOM SM6375", "SM6375");
        expectT3("QCOM SM6115", "SM6115");
        expectT3("QCOM SM4350", "SM4350");
        expectT3("QCOM SM2150", "SM2150");
        expectT3("QCOM chinese 骁龙680", "骁龙680");
        expectT3("QCOM SM6xxx shorthand", "SM6xxx");
    }

    private static void mediatekTests() {
        expectT1("MTK Dimensity 9500", "Dimensity 9500");
        expectT1("MTK Dimensity 9400", "Dimensity 9400");
        expectT1("MTK Dimensity 9300", "Dimensity 9300");
        expectT1("MTK Dimensity 9200", "Dimensity 9200");
        expectT1("MTK Dimensity 9000", "Dimensity 9000");
        expectT1("MTK MT6983", "MT6983");
        expectT2("MTK MT6893", "MT6893");

        expectT2("MTK Dimensity 8200", "Dimensity 8200");
        expectT2("MTK Dimensity 8100", "Dimensity 8100");
        expectT2("MTK Dimensity 8300", "Dimensity 8300");
        expectT2("MTK Dimensity 1200", "Dimensity 1200");
        expectT2("MTK Dimensity 1300", "Dimensity 1300");
        expectT2("MTK Dimensity 7200 is T2 not T3 720", "Dimensity 7200");
        expectT2("MTK Dimensity 7050", "Dimensity 7050");
        expectT2("MTK MT6833", "MT6833");
        expectT2("MTK MT6877", "MT6877");
        expectT2("MTK Dimensity 8000", "Dimensity 8000");
        expectT2("MTK MT68xx shorthand", "MT68xx");

        expectT3("MTK Dimensity 700", "Dimensity 700");
        expectT3("MTK Dimensity 720", "Dimensity 720");
        expectT3("MTK Dimensity 600", "Dimensity 600");
        expectT3("MTK Dimensity 6100+", "Dimensity 6100+");
        expectT3("MTK Dimensity 6020", "Dimensity 6020");
        expectT3("MTK Dimensity 6300", "Dimensity 6300");
        expectT3("MTK Helio G99", "Helio G99");
        expectT3("MTK Helio G85", "Helio G85");
        expectT3("MTK MT6765", "MT6765");
        expectT3("MTK MT6768", "MT6768");
        expectT3("MTK Helio P35", "Helio P35");
        expectT3("MTK chinese 天玑700", "天玑700");
        expectT3("MTK MT67xx shorthand", "MT67xx");
    }

    private static void kirinTests() {
        expectT1("Kirin 9000", "Kirin 9000");
        expectT1("Kirin 9000E", "Kirin 9000E");
        expectT1("Kirin 9000S", "Kirin 9000S");
        expectT1("Kirin 9010", "Kirin 9010");
        expectT1("Kirin 9020", "Kirin 9020");
        expectT1("Kirin 990", "Kirin 990");
        expectT1("Kirin 980", "Kirin 980");
        expectT1("Kirin hi3680", "hi3680");
        expectT1("Kirin hi3690", "hi3690");

        expectT2("Kirin 985", "Kirin 985");
        expectT2("Kirin 820", "Kirin 820");
        expectT2("Kirin 810", "Kirin 810");
        expectT2("Kirin 970", "Kirin 970");
        expectT2("Kirin 960", "Kirin 960");
        expectT2("Kirin hi3660", "hi3660");
        expectT2("Kirin hi3670", "hi3670");

        expectT3("Kirin 710", "Kirin 710");
        expectT3("Kirin 710A", "Kirin 710A");
        expectT3("Kirin 659", "Kirin 659");
        expectT3("Kirin 650", "Kirin 650");
        expectT3("Kirin 620", "Kirin 620");
        expectT3("Kirin 7", "Kirin 7");
        expectT3("Kirin 6", "Kirin 6");
        expectT3("Kirin hi6220", "hi6220");
        expectT3("Kirin hi6250", "hi6250");
        expectT3("Kirin hi6260", "hi6260");
        expectT3("Kirin hi6261", "hi6261");
        expectT3("Kirin hi6262", "hi6262");
        expectT3("Kirin 950 older", "Kirin 950");
    }

    private static void exynosTests() {
        expectT1("Exynos 2200", "Exynos 2200");
        expectT1("Exynos 2300", "Exynos 2300");
        expectT1("Exynos 2400", "Exynos 2400");
        expectT1("Exynos 9810", "Exynos 9810");
        expectT1("Exynos 9820", "Exynos 9820");
        expectT1("Exynos 990", "Exynos 990");
        expectT1("Exynos 1080", "Exynos 1080");
        expectT1("Exynos 2100", "Exynos 2100");
        expectT1("Exynos s5e9925", "s5e9925");
        expectT1("Exynos s5e9820", "s5e9820");
        expectT1("Exynos s5e99xx shorthand", "s5e99xx");

        expectT2("Exynos 1380", "Exynos 1380");
        expectT2("Exynos 1280", "Exynos 1280");
        expectT2("Exynos 850", "Exynos 850");
        expectT2("Exynos 9610", "Exynos 9610");
        expectT2("Exynos 9611", "Exynos 9611");
        expectT2("Exynos 8895", "Exynos 8895");
        expectT2("Exynos s5e8815", "s5e8815");
        expectT2("Exynos s5e9610", "s5e9610");

        expectT3("Exynos 5422", "Exynos 5422");
        expectT3("Exynos 5433", "Exynos 5433");
        expectT3("Exynos 5520", "Exynos 5520");
        expectT3("Exynos 6500", "Exynos 6500");
        expectT3("Exynos 7885", "Exynos 7885");
        expectT3("Exynos 7904", "Exynos 7904");
        expectT3("Exynos s5e5420", "s5e5420");
        expectT3("Exynos s5e6500", "s5e6500");
        expectT3("Exynos s5e5xxx shorthand", "s5e5xxx");
    }

    private static void tensorTests() {
        expectT1("Tensor Google Tensor G3", "Google Tensor G3");
        expectT1("Tensor Tensor G3", "Tensor G3");
        expectT1("Tensor Tensor G4", "Tensor G4");
        expectT1("Tensor zuma", "zuma");
        expectT1("Tensor zumapro", "zumapro");

        expectT2("Tensor Google Tensor G1", "Google Tensor G1");
        expectT2("Tensor Tensor G2", "Tensor G2");
        expectT2("Tensor GS101", "GS101");
        expectT2("Tensor GS201", "GS201");
    }

    private static void unisocTests() {
        expectT1("Unisoc T9100", "T9100");
        expectT1("Unisoc T920", "T920");
        expectT1("Unisoc T900", "T900");
        expectT1("Unisoc branded T9100", "Unisoc T9100");
        expectT1("Unisoc T9xx shorthand", "T9xx");

        expectT2("Unisoc T820", "T820");
        expectT2("Unisoc T810", "T810");

        expectT3("Unisoc T760", "T760");
        expectT3("Unisoc T770", "T770");
        expectT3("Unisoc T618", "T618");
        expectT3("Unisoc T612", "T612");
        expectT3("Unisoc T610", "T610");
        expectT3("Unisoc T310", "T310");
        expectT3("Unisoc SC9863", "SC9863");
        expectT3("Unisoc SC9863A", "SC9863A");
        expectT3("Unisoc SC98xx shorthand", "SC98xx");
    }

    private static void vendorPriorityTests() {
        // 高通优先于联发科：同时出现时只看高通规则。
        expectTierWithRam("vendor priority Qualcomm before MediaTek",
            "Snapdragon 888 Dimensity 7200", "8000", SocMatrix.TIER_T1);
        // 联发科优先于麒麟。
        expectTierWithRam("vendor priority MediaTek before Kirin",
            "Dimensity 7200 Kirin 9000", "2000", SocMatrix.TIER_T2);
        // 麒麟优先于 Exynos：Kirin 710 是 T3，不能被 Exynos 2200 的 T1 抢走。
        expectTierWithRam("vendor priority Kirin before Exynos",
            "Kirin 710 Exynos 2200", "8000", SocMatrix.TIER_T3);
        // Exynos 优先于展锐。
        expectTierWithRam("vendor priority Exynos before Unisoc",
            "Exynos 5422 Unisoc T9100", "8000", SocMatrix.TIER_T3);
        // 展锐最后；T9100 走 T1。
        expectTierWithRam("vendor priority Unisoc last",
            "Unisoc T9100", "2000", SocMatrix.TIER_T1);
    }

    private static void ramFallbackTests() {
        // 有厂商但型号无法识别：走 RAM 兜底。
        expectTierWithRam("RAM fallback 7000 -> T1", "Qualcomm Snapdragon", "7000",
            SocMatrix.TIER_T1);
        expectTierWithRam("RAM fallback 6999 -> T2", "Qualcomm Snapdragon", "6999",
            SocMatrix.TIER_T2);
        expectTierWithRam("RAM fallback 4500 -> T3", "Qualcomm Snapdragon", "4500",
            SocMatrix.TIER_T3);
        expectTierWithRam("RAM fallback 4501 -> T2", "Qualcomm Snapdragon", "4501",
            SocMatrix.TIER_T2);
        expectTierWithRam("RAM fallback 0 -> T2", "Qualcomm Snapdragon", "0",
            SocMatrix.TIER_T2);
        expectTierWithRam("RAM fallback -1 -> T2", "Qualcomm Snapdragon", "-1",
            SocMatrix.TIER_T2);
        expectTierWithRam("RAM fallback missing -> T2", "Qualcomm Snapdragon", null,
            SocMatrix.TIER_T2);
        expectTierWithRam("RAM fallback unknown vendor high -> T1", "Unknown SoC", "8000",
            SocMatrix.TIER_T1);
        expectTierWithRam("RAM fallback unknown vendor low -> T3", "Unknown SoC", "4000",
            SocMatrix.TIER_T3);
        expectTierWithRam("RAM fallback unknown vendor middle -> T2", "Unknown SoC", "6000",
            SocMatrix.TIER_T2);

        check("RAM direct overload 7000 -> T1",
            SocMatrix.TIER_T1.equals(SocMatrix.cpuTier("", "", "Qualcomm Snapdragon", "", 7000)));
        check("RAM direct overload 4500 -> T3",
            SocMatrix.TIER_T3.equals(SocMatrix.cpuTier("", "", "Qualcomm Snapdragon", "", 4500)));
        check("RAM direct overload missing -> T2",
            SocMatrix.TIER_T2.equals(SocMatrix.cpuTier("", "", "Qualcomm Snapdragon", "", 0)));
        check("CPU fingerprint overload",
            SocMatrix.TIER_T1.equals(SocMatrix.cpuTier(
                facts(null, null, "SM8650", null, "8000"))));
        check("CPU fingerprint null safe",
            SocMatrix.TIER_T2.equals(SocMatrix.cpuTier((DeviceFingerprint) null)));
    }

    private static void labelTests() {
        check("label Adreno", "Adreno".equals(SocMatrix.gpuRouteLabel(SocMatrix.GPU_ADRENO)));
        check("label non Adreno", "非 Adreno 安全路线".equals(
            SocMatrix.gpuRouteLabel(SocMatrix.GPU_NON_ADRENO)));
        check("label unknown GPU route defaults safe",
            "非 Adreno 安全路线".equals(SocMatrix.gpuRouteLabel("anything")));
        check("label T1", "T1".equals(SocMatrix.cpuTierLabel(SocMatrix.TIER_T1)));
        check("label T2", "T2".equals(SocMatrix.cpuTierLabel(SocMatrix.TIER_T2)));
        check("label T3", "T3".equals(SocMatrix.cpuTierLabel(SocMatrix.TIER_T3)));
    }

    // ---- helpers ----

    private static void expectT1(String label, String socModel) {
        expectTierWithRam(label, socModel, "2000", SocMatrix.TIER_T1);
    }

    private static void expectT2(String label, String socModel) {
        expectTierWithRam(label, socModel, "8000", SocMatrix.TIER_T2);
    }

    private static void expectT3(String label, String socModel) {
        expectTierWithRam(label, socModel, "8000", SocMatrix.TIER_T3);
    }

    private static void expectTierWithRam(String label, String socModel, String ramMb,
                                          String expected) {
        DeviceFingerprint fp = facts(null, null, socModel, null, ramMb);
        check(label + " -> " + expected, expected.equals(SocMatrix.cpuTier(fp)));
    }

    private static void expectGpu(String label, String renderer, String vendor, String socModel,
                                  String board, String expected) {
        DeviceFingerprint fp = facts(renderer, vendor, socModel, board, null);
        String actual = SocMatrix.gpuRoute(fp);
        check(label + " -> " + expected, expected.equals(actual));
    }

    private static DeviceFingerprint facts(String renderer, String vendor, String socModel,
                                           String board, String ramMb) {
        Map<String, String> facts = new LinkedHashMap<>();
        put(facts, DeviceFingerprint.GL_RENDERER, renderer);
        put(facts, DeviceFingerprint.GL_VENDOR, vendor);
        put(facts, DeviceFingerprint.SOC_MODEL, socModel);
        put(facts, DeviceFingerprint.BOARD, board);
        put(facts, DeviceFingerprint.RAM_MB, ramMb);
        return new DeviceFingerprint(facts, 0L);
    }

    private static void put(Map<String, String> facts, String key, String value) {
        if (value != null && !value.isEmpty()) facts.put(key, value);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        }
        else {
            failed++;
            System.out.println("!!!!!!!! FAIL: " + name + " !!!!!!!!");
        }
    }
}
