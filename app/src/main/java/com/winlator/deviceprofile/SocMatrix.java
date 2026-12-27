package com.winlator.deviceprofile;

import java.util.regex.Pattern;

/**
 * 设备 GPU 路线与 CPU 档位矩阵。纯 Java，不依赖 Android / R，也不做任何 IO。
 *
 * <p>GPU 只有两条路线且固定优先级：先判 Adreno，再判非 Adreno，均未命中时仍落到
 * 非 Adreno。CPU 先按固定厂商优先级识别厂商，再只使用该厂商的档位规则；每一档
 * 从更具体的型号写到更通用的型号，第一个命中的规则立即返回。因此任何输入都只会
 * 得到唯一结果，不会出现随机或网络依赖。</p>
 */
public final class SocMatrix {
    public static final String GPU_ADRENO = "adreno";
    public static final String GPU_NON_ADRENO = "nonadreno";
    public static final String TIER_T1 = "t1";
    public static final String TIER_T2 = "t2";
    public static final String TIER_T3 = "t3";

    private static final String QUALCOMM = "qualcomm";
    private static final String MEDIATEK = "mediatek";
    private static final String KIRIN = "kirin";
    private static final String EXYNOS = "exynos";
    private static final String TENSOR = "tensor";
    private static final String UNISOC = "unisoc";

    // GPU：只有第一个分支能给出 Adreno，非 Adreno 是安全默认值。
    // SM 只匹配紧跟数字的 SM8xxx 等硬件编号，避免把三星板号 SM-G991B 误当高通。
    private static final Pattern ADRENO_SIGNAL = Pattern.compile(
        "adreno|qualcomm|qcom|snapdragon|骁龙|(?<![a-z0-9])(?:sm|sdm|msm)(?:\\d{3,4}|[24678]xxx)"
        + "|(?<![a-z0-9])sm(?![a-z0-9-])");

    // 非 Adreno：hi 必须跟 3~4 位数字（hi6250 等），Txxx 指 T 后接 3~4 位数字。
    private static final Pattern NON_ADRENO_SIGNAL = Pattern.compile(
        "mali|immortalis|arm|mediatek|mtk|helio|dimensity|天玑|"
        + "(?<![a-z0-9])mt\\d{3,4}|kirin|hisilicon|hisi|麒麟|"
        + "(?<![a-z0-9])hi\\d{3,4}|exynos|(?<![a-z0-9])s5e\\d{3,4}|"
        + "tensor|google|展锐|unisoc|spreadtrum|(?<![a-z0-9])sc98\\d*|"
        + "powervr|(?<!sm-)(?<![a-z0-9])t\\d{3,4}");

    // CPU 厂商识别。固定优先级：Qualcomm → MediaTek → Kirin/HiSilicon → Exynos →
    // Tensor → Unisoc。Qualcomm 复用 ADRENO_SIGNAL（Adreno 也说明是高通平台）。
    private static final Pattern VENDOR_MEDIATEK = Pattern.compile(
        "mediatek|mtk|dimensity|天玑|helio|(?<![a-z0-9])mt(?:\\d{3,4}|(?:69|68|67)xx)");
    private static final Pattern VENDOR_KIRIN = Pattern.compile(
        "kirin|hisilicon|hisi|麒麟|(?<![a-z0-9])hi\\d{3,4}");
    private static final Pattern VENDOR_EXYNOS = Pattern.compile(
        "exynos|(?<![a-z0-9])s5e(?:\\d{3,4}|[0-9]{1,3}xx)");
    private static final Pattern VENDOR_TENSOR = Pattern.compile(
        "tensor|google|(?<![a-z0-9])gs(?:101|201)(?![0-9])|zuma");
    private static final Pattern VENDOR_UNISOC = Pattern.compile(
        "unisoc|spreadtrum|展锐|(?<![a-z0-9])sc98\\d*|(?<!sm-)(?<![a-z0-9])(?:t\\d{3,4}|t9xx)");

    /**
     * 识别 CPU 档位前先把 GPU 型号从合并文本中遮掉。
     * 例如 "Adreno (TM) 640" 的 640 是显卡型号，不能被 6xx 低端 CPU 规则误吃。
     */
    private static final Pattern GPU_MODEL = Pattern.compile(
        "adreno\\s*(?:\\(tm\\)\\s*)?\\d{3,4}[a-z]*"
        + "|mali[\\s\\-]*(?:g|t)?\\s*\\d{1,3}(?:\\s*mp\\d+)?(?:\\s*mc\\d+)?"
        + "|immortalis[\\s\\-]*(?:g)?\\s*\\d{3,4}(?:\\s*mp\\d+)?(?:\\s*mc\\d+)?"
        + "|powervr[\\s\\-]*[a-z0-9]*");

    /**
     * 冲突输入（同时出现多个厂商名字）时，厂商优先级决定规则集；其他厂商自己的
     * “品牌 + 型号”片段要先遮掉，避免例如 Kirin 9000 的 9000 被 MediaTek 的
     * 9000 规则误吃。这里只遮品牌及其紧邻型号，不动当前厂商的字段。
     */
    private static final Pattern QCOM_MASK = Pattern.compile(
        "(?:(?:qualcomm|qcom)(?:[\\s\\-]*snapdragon)?|snapdragon|骁龙|adreno)"
        + "[\\s\\-]*(?:\\(tm\\)[\\s\\-]*)?"
        + "(?:8s?\\s*\\+?\\s*gen|8\\s*elite|7s?\\s*\\+?\\s*gen|[246]s?\\s*gen|\\d{3,4}[a-z]*)?"
        + "|(?<![a-z0-9])(?:sm|sdm|msm)(?:\\d{3,4}|[24678]xxx)");
    private static final Pattern MEDIATEK_MASK = Pattern.compile(
        "(?:(?:mediatek|mtk)(?:[\\s\\-]*(?:dimensity|helio))?|dimensity|天玑|helio)"
        + "[\\s\\-]*(?:g\\d{1,3}|p\\d{1,3}|mtk?(?:\\d{3,4}|(?:69|68|67)xx)|\\d{3,4}[a-z+]*)?"
        + "|(?<![a-z0-9])mtk?(?:\\d{3,4}|(?:69|68|67)xx)"
        + "|(?<![a-z0-9])g\\d{2}(?![0-9])");
    private static final Pattern KIRIN_MASK = Pattern.compile(
        "(?:kirin|hisilicon|hisi|麒麟)[\\s\\-]*(?:\\d{3,4}[a-z]*|\\d(?![0-9]))?"
        + "|(?<![a-z0-9])hi(?:si)?\\d{3,4}");
    private static final Pattern EXYNOS_MASK = Pattern.compile(
        "exynos[\\s\\-]*(?:\\d{3,4}[a-z]*)?"
        + "|(?<![a-z0-9])s5e(?:\\d{3,4}|[0-9]{1,3}xx)");
    private static final Pattern TENSOR_MASK = Pattern.compile(
        "(?:tensor|google(?:[\\s\\-]*tensor)?)[\\s\\-]*(?:g[1-4])?"
        + "|(?<![a-z0-9])gs(?:101|201)(?![0-9])"
        + "|(?<![a-z0-9])zuma(?:pro)?");
    private static final Pattern UNISOC_MASK = Pattern.compile(
        "(?:unisoc|spreadtrum|展锐)[\\s\\-]*(?:t\\d{3,4}|t9xx|sc98\\d*)?"
        + "|(?<![a-z0-9])(?:sc98\\d*|t9(?:\\d{2,3}|xx)|t8\\d{2,3}|t7\\d{2,3}|t6\\d{2,3}|t310)");

    // ---- 骁龙：T1 8 Elite / 8 Gen / 8+ Gen / 888 / 870 / 865 / SM8xxx（排除 8s Gen 的 SM8635/8735）
    //      → T2 8s Gen / 7+ Gen / 778G 等 / SM7xxx → T3 6 系及以下。
    private static final Pattern QCOM_T1_ELITE = Pattern.compile(
        "(?<![a-z0-9])8\\s*elite(?![a-z0-9])");
    private static final Pattern QCOM_T1_GEN8 = Pattern.compile(
        "(?<![a-z0-9])8\\s*\\+?\\s*gen(?![a-z0-9])");
    private static final Pattern QCOM_T1_FLAGSHIP = Pattern.compile(
        "(?<![0-9])(?:888|870|865|855|845|835)(?![0-9])");
    private static final Pattern QCOM_T1_SM8 = Pattern.compile(
        "(?<![a-z0-9])(?:sm|sdm|msm)8(?:(?!635|735)\\d{3}|xxx)(?![0-9])");

    private static final Pattern QCOM_T2_GEN8S = Pattern.compile(
        "(?<![a-z0-9])8s\\s*gen(?![a-z0-9])");
    private static final Pattern QCOM_T2_GEN7 = Pattern.compile(
        "(?<![a-z0-9])7s?\\s*\\+?\\s*gen(?![a-z0-9])");
    private static final Pattern QCOM_T2_MIDG = Pattern.compile(
        "(?<![a-z0-9])(?:778|768|780|782)g(?![a-z0-9])");
    private static final Pattern QCOM_T2_SM7 = Pattern.compile(
        "(?<![a-z0-9])(?:sm|sdm|msm)(?:7(?:\\d{3}|xxx)|8635|8735|7475|7675)(?![0-9])");
    private static final Pattern QCOM_T2_BARE7XX = Pattern.compile(
        "(?<![0-9])7\\d{2}(?![0-9])");

    private static final Pattern QCOM_T3_SM_LOW = Pattern.compile(
        "(?<![a-z0-9])(?:sm|sdm|msm)[246](?:\\d{3}|xxx)(?![0-9])");
    private static final Pattern QCOM_T3_BARE_LOW = Pattern.compile(
        "(?<![0-9])(?:6\\d{2}|4\\d{2}|2\\d{2})(?![0-9])");
    private static final Pattern QCOM_T3_GEN_LOW = Pattern.compile(
        "(?<![a-z0-9])[246]s?\\s*gen(?![a-z0-9])");

    // ---- 天玑：MT69xx 与 9xxx 为 T1，MT68xx 与 8xxx/7xxx/1xxx 为 T2，
    //      MT67xx 与 700/720/600/6xxx/Helio G 为 T3。7200 先被 T2 的 7200 命中，
    //      T3 的 720 带数字边界，不会截断 7200。
    private static final Pattern MTK_T1_FLAGSHIP = Pattern.compile(
        "(?<![0-9])(?:9500|9400|9300|9200|9000)(?![0-9])");
    private static final Pattern MTK_T1_MT69 = Pattern.compile(
        "(?<![a-z0-9])mtk?69(?:\\d{2}|xx)(?![0-9])");
    private static final Pattern MTK_T2_UPPERMID = Pattern.compile(
        "(?<![0-9])(?:8300|8200|8100|8000|7200|7050|1300|1200)(?![0-9])");
    private static final Pattern MTK_T2_MT68 = Pattern.compile(
        "(?<![a-z0-9])mtk?68(?:\\d{2}|xx)(?![0-9])");
    private static final Pattern MTK_T3_LOWERMID = Pattern.compile(
        "(?<![0-9])(?:6300|6100|6020|720|700|600)(?![0-9])");
    private static final Pattern MTK_T3_MT67 = Pattern.compile(
        "(?<![a-z0-9])mtk?67(?:\\d{2}|xx)(?![0-9])");
    private static final Pattern MTK_T3_HELIO_G = Pattern.compile(
        "helio[\\s\\-]*g\\d{1,3}|(?<![a-z0-9])g\\d{2}(?![0-9])");
    private static final Pattern MTK_T3_HELIO_P = Pattern.compile(
        "helio[\\s\\-]*p\\d{1,3}");

    // ---- 麒麟：9000/9010/9020/990/980 与 hi3680/3690 为 T1；985/820/810/970/960
    //      与 hi3660/3670 为 T2；710/710A/659/650/620、kirin7/6 与 hi62xx 为 T3。
    private static final Pattern KIRIN_T1 = Pattern.compile(
        "(?<![0-9])(?:9000|9010|9020|990|980)(?![0-9])");
    private static final Pattern KIRIN_T1_HI = Pattern.compile(
        "(?<![a-z0-9])hi(?:si)?(?:3680|3690)(?![0-9])");
    private static final Pattern KIRIN_T2 = Pattern.compile(
        "(?<![0-9])(?:985|820|810|970|960)(?![0-9])");
    private static final Pattern KIRIN_T2_HI = Pattern.compile(
        "(?<![a-z0-9])hi(?:si)?(?:3660|3670)(?![0-9])");
    private static final Pattern KIRIN_T3 = Pattern.compile(
        "(?<![0-9])(?:710|659|650|620)(?![0-9])");
    private static final Pattern KIRIN_T3_SERIES = Pattern.compile(
        "kirin[\\s\\-]*[76](?![0-9])");
    private static final Pattern KIRIN_T3_HI = Pattern.compile(
        "(?<![a-z0-9])hi(?:si)?(?:6220|6250|6260|6261|6262)(?![0-9])");
    private static final Pattern KIRIN_T3_OLD = Pattern.compile(
        "(?<![0-9])(?:955|950|940|935|930|925|920|910)(?![0-9])");

    // ---- Exynos：2200/2300/2400/9810/9820/990/1080/2100 与 s5e99xx/s5e98xx 为 T1；
    //      1380/1280/850/9610/9611/8895 与 s5e88xx/s5e96xx 为 T2；
    //      5422/5433/5520/6500/7885/7904 与 s5e5xxx/s5e6xxx 为 T3。
    private static final Pattern EXY_T1 = Pattern.compile(
        "(?<![0-9])(?:2200|2300|2400|9810|9820|990|1080|2100)(?![0-9])");
    private static final Pattern EXY_T1_CODE = Pattern.compile(
        "(?<![a-z0-9])s5e(?:99|98)(?:\\d{2}|xx)(?![0-9])");
    private static final Pattern EXY_T2 = Pattern.compile(
        "(?<![0-9])(?:1380|1280|850|9610|9611|8895)(?![0-9])");
    private static final Pattern EXY_T2_CODE = Pattern.compile(
        "(?<![a-z0-9])s5e(?:88|96)(?:\\d{2}|xx)(?![0-9])");
    private static final Pattern EXY_T3 = Pattern.compile(
        "(?<![0-9])(?:5422|5433|5520|6500|7885|7904)(?![0-9])");
    private static final Pattern EXY_T3_CODE = Pattern.compile(
        "(?<![a-z0-9])s5e(?:5|6)(?:\\d{3}|xxx)(?![0-9])");

    // ---- Tensor：zuma/zumapro 与 G3/G4 为 T1；GS101/GS201 与 G1/G2 为 T2。
    private static final Pattern TENSOR_T1 = Pattern.compile(
        "(?<![a-z0-9])zuma(?:pro)?(?![a-z0-9])|(?<![a-z0-9])g[34](?![a-z0-9])");
    private static final Pattern TENSOR_T2 = Pattern.compile(
        "(?<![a-z0-9])g[12](?![a-z0-9])|(?<![a-z0-9])gs(?:101|201)(?![0-9])");

    // ---- 展锐：T9xx/T9100 为 T1，T820/T810 为 T2，T7xx/T6xx/T310/SC98xx 为 T3。
    private static final Pattern UNISOC_T1 = Pattern.compile(
        "(?<![a-z0-9])t9(?:\\d{2,3}|xx)(?![0-9])");
    private static final Pattern UNISOC_T2 = Pattern.compile(
        "(?<![a-z0-9])t8\\d{2,3}(?![0-9])");
    private static final Pattern UNISOC_T3 = Pattern.compile(
        "(?<![a-z0-9])(?:t7\\d{2,3}|t6\\d{2,3}|t310|sc98\\d*)(?![0-9])");

    private SocMatrix() {
    }

    public static String gpuRoute(DeviceFingerprint fingerprint) {
        if (fingerprint == null) return gpuRoute("", "", "", "");
        return gpuRoute(fingerprint.get(DeviceFingerprint.GL_RENDERER),
            fingerprint.get(DeviceFingerprint.GL_VENDOR),
            fingerprint.get(DeviceFingerprint.SOC_MODEL),
            fingerprint.get(DeviceFingerprint.BOARD));
    }

    public static String gpuRoute(String glRenderer, String glVendor, String socModel, String board) {
        String all = lowerJoin(glRenderer, glVendor, socModel, board);
        // 第 1 步：只要出现任一 Adreno 信号即为 Adreno，即使同时出现 Mali 等冲突字段。
        if (ADRENO_SIGNAL.matcher(all).find()) return GPU_ADRENO;
        // 第 2 步：非 Adreno 信号。
        if (NON_ADRENO_SIGNAL.matcher(all).find()) return GPU_NON_ADRENO;
        // 第 3 步：读不到或都不命中，安全地落到非 Adreno，绝不猜 Adreno。
        return GPU_NON_ADRENO;
    }

    public static String cpuTier(DeviceFingerprint fingerprint) {
        if (fingerprint == null) return cpuTier("", "", "", "", 0);
        return cpuTier(fingerprint.get(DeviceFingerprint.GL_RENDERER),
            fingerprint.get(DeviceFingerprint.GL_VENDOR),
            fingerprint.get(DeviceFingerprint.SOC_MODEL),
            fingerprint.get(DeviceFingerprint.BOARD),
            parseRamMb(fingerprint.get(DeviceFingerprint.RAM_MB)));
    }

    public static String cpuTier(String glRenderer, String glVendor, String socModel, String board, int ramMb) {
        String all = lowerJoin(glRenderer, glVendor, socModel, board);
        String vendor = detectVendor(all);
        if (vendor != null) {
            String tierText = GPU_MODEL.matcher(all).replaceAll(" ");
            tierText = maskOtherVendors(tierText, vendor);
            String tier = classifyVendorTier(vendor, tierText);
            if (tier != null) return tier;
        }
        // 厂商型号都未命中、厂商无法识别，或 RAM 缺失/非法时，使用唯一的 RAM 兜底。
        return ramFallback(ramMb);
    }

    public static String gpuRouteLabel(String route) {
        return GPU_ADRENO.equals(route) ? "Adreno" : "非 Adreno 安全路线";
    }

    public static String cpuTierLabel(String tier) {
        if (TIER_T1.equals(tier)) return "T1";
        if (TIER_T3.equals(tier)) return "T3";
        return "T2";
    }

    private static String lowerJoin(String glRenderer, String glVendor, String socModel, String board) {
        return lower(glRenderer) + " " + lower(glVendor) + " " + lower(socModel) + " " + lower(board);
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
    }

    private static int parseRamMb(String value) {
        if (value == null) return 0;
        try {
            return Integer.parseInt(value.trim());
        }
        catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String detectVendor(String all) {
        if (ADRENO_SIGNAL.matcher(all).find()) return QUALCOMM;
        if (VENDOR_MEDIATEK.matcher(all).find()) return MEDIATEK;
        if (VENDOR_KIRIN.matcher(all).find()) return KIRIN;
        if (VENDOR_EXYNOS.matcher(all).find()) return EXYNOS;
        if (VENDOR_TENSOR.matcher(all).find()) return TENSOR;
        if (VENDOR_UNISOC.matcher(all).find()) return UNISOC;
        return null;
    }

    /** 遮掉其他厂商的品牌 + 型号片段，只保留已选厂商的规则输入。 */
    private static String maskOtherVendors(String text, String vendor) {
        if (!QUALCOMM.equals(vendor)) text = QCOM_MASK.matcher(text).replaceAll(" ");
        if (!MEDIATEK.equals(vendor)) text = MEDIATEK_MASK.matcher(text).replaceAll(" ");
        if (!KIRIN.equals(vendor)) text = KIRIN_MASK.matcher(text).replaceAll(" ");
        if (!EXYNOS.equals(vendor)) text = EXYNOS_MASK.matcher(text).replaceAll(" ");
        if (!TENSOR.equals(vendor)) text = TENSOR_MASK.matcher(text).replaceAll(" ");
        if (!UNISOC.equals(vendor)) text = UNISOC_MASK.matcher(text).replaceAll(" ");
        return text;
    }

    /**
     * 每个厂商内部严格按“更具体型号优先、通用规则放后”的顺序检查，命中即返回。
     * 返回 null 表示该厂商没有可识别型号，交给 RAM 兜底。
     */
    private static String classifyVendorTier(String vendor, String text) {
        if (QUALCOMM.equals(vendor)) return qualcommTier(text);
        if (MEDIATEK.equals(vendor)) return mediatekTier(text);
        if (KIRIN.equals(vendor)) return kirinTier(text);
        if (EXYNOS.equals(vendor)) return exynosTier(text);
        if (TENSOR.equals(vendor)) return tensorTier(text);
        if (UNISOC.equals(vendor)) return unisocTier(text);
        return null;
    }

    private static String qualcommTier(String text) {
        if (QCOM_T1_ELITE.matcher(text).find()) return TIER_T1;
        if (QCOM_T1_GEN8.matcher(text).find()) return TIER_T1;
        if (QCOM_T1_FLAGSHIP.matcher(text).find()) return TIER_T1;
        if (QCOM_T1_SM8.matcher(text).find()) return TIER_T1;
        if (QCOM_T2_GEN8S.matcher(text).find()) return TIER_T2;
        if (QCOM_T2_GEN7.matcher(text).find()) return TIER_T2;
        if (QCOM_T2_MIDG.matcher(text).find()) return TIER_T2;
        if (QCOM_T2_SM7.matcher(text).find()) return TIER_T2;
        if (QCOM_T2_BARE7XX.matcher(text).find()) return TIER_T2;
        if (QCOM_T3_SM_LOW.matcher(text).find()) return TIER_T3;
        if (QCOM_T3_BARE_LOW.matcher(text).find()) return TIER_T3;
        if (QCOM_T3_GEN_LOW.matcher(text).find()) return TIER_T3;
        return null;
    }

    private static String mediatekTier(String text) {
        if (MTK_T1_FLAGSHIP.matcher(text).find()) return TIER_T1;
        if (MTK_T1_MT69.matcher(text).find()) return TIER_T1;
        if (MTK_T2_UPPERMID.matcher(text).find()) return TIER_T2;
        if (MTK_T2_MT68.matcher(text).find()) return TIER_T2;
        if (MTK_T3_LOWERMID.matcher(text).find()) return TIER_T3;
        if (MTK_T3_MT67.matcher(text).find()) return TIER_T3;
        if (MTK_T3_HELIO_G.matcher(text).find()) return TIER_T3;
        if (MTK_T3_HELIO_P.matcher(text).find()) return TIER_T3;
        return null;
    }

    private static String kirinTier(String text) {
        if (KIRIN_T1.matcher(text).find()) return TIER_T1;
        if (KIRIN_T1_HI.matcher(text).find()) return TIER_T1;
        if (KIRIN_T2.matcher(text).find()) return TIER_T2;
        if (KIRIN_T2_HI.matcher(text).find()) return TIER_T2;
        if (KIRIN_T3.matcher(text).find()) return TIER_T3;
        if (KIRIN_T3_SERIES.matcher(text).find()) return TIER_T3;
        if (KIRIN_T3_HI.matcher(text).find()) return TIER_T3;
        if (KIRIN_T3_OLD.matcher(text).find()) return TIER_T3;
        return null;
    }

    private static String exynosTier(String text) {
        if (EXY_T1.matcher(text).find()) return TIER_T1;
        if (EXY_T1_CODE.matcher(text).find()) return TIER_T1;
        if (EXY_T2.matcher(text).find()) return TIER_T2;
        if (EXY_T2_CODE.matcher(text).find()) return TIER_T2;
        if (EXY_T3.matcher(text).find()) return TIER_T3;
        if (EXY_T3_CODE.matcher(text).find()) return TIER_T3;
        return null;
    }

    private static String tensorTier(String text) {
        if (TENSOR_T1.matcher(text).find()) return TIER_T1;
        if (TENSOR_T2.matcher(text).find()) return TIER_T2;
        return null;
    }

    private static String unisocTier(String text) {
        if (UNISOC_T1.matcher(text).find()) return TIER_T1;
        if (UNISOC_T2.matcher(text).find()) return TIER_T2;
        if (UNISOC_T3.matcher(text).find()) return TIER_T3;
        return null;
    }

    private static String ramFallback(int ramMb) {
        // 缺失 / 非正数按“否则”处理，固定为 T2。
        if (ramMb <= 0) return TIER_T2;
        if (ramMb >= 7000) return TIER_T1;
        if (ramMb <= 4500) return TIER_T3;
        return TIER_T2;
    }
}
