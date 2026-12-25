package com.winlator.container;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 新建容器时预装的本地运行库包（VC++ / d3dx9 / d3dcompiler / OpenAL / 中文字体）。
 *
 * 约定：assets/container_addons.tzst，条目路径相对"容器根目录"，例如
 *   .wine/drive_c/windows/system32/msvcp140.dll
 *   .wine/drive_c/windows/syswow64/msvcp140.dll
 *   .wine/drive_c/windows/Fonts/simhei.ttf
 *
 * 原则：
 *  - 纯本地：整条链路只读 assets 或本地文件，不发起任何网络请求。
 *  - 幂等：解压成功后在容器里写版本标记（.wine/.container_addons），命中即跳过；
 *          解压时目标文件已存在就保留原文件（用户可能已经手动替换过的 DLL 不被覆盖）。
 *  - 不阻塞：调用方必须 try/catch；包缺失、包损坏、单个条目失败都只让结果变成 MISSING/FAILED，
 *          容器创建流程继续。失败时不写标记，下次再试。
 *
 * 这个类不引用任何 Android API，方便用普通 javac/java 做自检。
 */
public final class ContainerAddons {
    /** assets 下的包名。 */
    public static final String ASSET = "container_addons.tzst";
    /** 标记文件，相对容器根目录（容器根 = 含 .wine 的那个目录）。 */
    public static final String MARKER = ".wine/.container_addons";
    /** 包内容变更时递增；标记里存的也是它。 */
    public static final String VERSION = "1";

    private static final int BUFFER_SIZE = 64 * 1024;

    public enum Status {
        /** 标记已是当前版本，什么都没做。 */
        UP_TO_DATE,
        /** 这次解压了内容。 */
        INSTALLED,
        /** 包不存在（没打进 APK）。 */
        MISSING,
        /** 包读不出来 / 解压中途出错。 */
        FAILED
    }

    public static final class Result {
        public final Status status;
        public final int extracted;
        public final int keptExisting;
        public final int skipped;
        public final String message;

        Result(Status status, int extracted, int keptExisting, int skipped, String message) {
            this.status = status;
            this.extracted = extracted;
            this.keptExisting = keptExisting;
            this.skipped = skipped;
            this.message = message;
        }
    }

    /** 解压源：必须返回已经解掉压缩的 tar 流（zstd 解压在 Android 胶水里做）。null 表示包不存在。 */
    public interface Source {
        InputStream open() throws IOException;
    }

    private ContainerAddons() {}

    /** 标记文件路径。 */
    public static File markerFile(File containerDir) {
        return new File(containerDir, MARKER);
    }

    /** 标记是否已经是这个版本。 */
    public static boolean isUpToDate(File containerDir, String version) {
        if (containerDir == null || version == null) return false;
        File marker = markerFile(containerDir);
        if (!marker.isFile()) return false;
        String text = readSmallText(marker);
        return text != null && version.equals(text.trim());
    }

    private static String readSmallText(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = new byte[256];
            int count = in.read(data);
            if (count <= 0) return null;
            return new String(data, 0, count, StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            return null;
        }
    }

    /**
     * 幂等安装入口。任何异常都在这里兜住，返回 FAILED，不会向上抛。
     */
    public static Result installIfNeeded(File containerDir, Source source, String version) {
        try {
            if (source == null) return new Result(Status.MISSING, 0, 0, 0, "no source");
            if (containerDir == null || !containerDir.isDirectory()) {
                return new Result(Status.FAILED, 0, 0, 0, "container dir missing: " + containerDir);
            }
            if (isUpToDate(containerDir, version)) {
                return new Result(Status.UP_TO_DATE, 0, 0, 0, "version " + version + " already installed");
            }

            InputStream stream;
            try {
                stream = source.open();
            }
            catch (IOException e) {
                // assets 里没有这个包时的正常路径，不是错误。
                return new Result(Status.MISSING, 0, 0, 0, "addon package not found: " + e.getMessage());
            }
            if (stream == null) {
                return new Result(Status.MISSING, 0, 0, 0, "addon package not found");
            }

            return extractTarStream(containerDir, stream, version);
        }
        catch (Throwable e) {
            return new Result(Status.FAILED, 0, 0, 0, "extract failed: " + e);
        }
    }

    /**
     * 解压一个已经解掉 zstd 的 tar 流。自检用这个入口，省得在测试里造 zstd 压缩器。
     */
    static Result extractTarStream(File containerDir, InputStream tarStream, String version) {
        int extracted = 0, kept = 0, skipped = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(new BufferedInputStream(tarStream, BUFFER_SIZE))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (!tar.canReadEntryData(entry)) {
                    skipped++;
                    continue;
                }

                String name = normalizeEntryName(entry.getName());
                if (name == null) {
                    // 绝对路径 / .. / 空条目：直接跳过，绝不写到容器目录外面。
                    skipped++;
                    continue;
                }

                File target = new File(containerDir, name);
                if (!isInside(containerDir, target)) {
                    skipped++;
                    continue;
                }

                if (entry.isDirectory()) {
                    if (!target.isDirectory()) target.mkdirs();
                    continue;
                }

                if (target.exists()) {
                    // 保留用户已有的文件，不覆盖。
                    kept++;
                    continue;
                }

                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                    skipped++;
                    continue;
                }

                if (entry.isSymbolicLink()) {
                    try {
                        Files.createSymbolicLink(target.toPath(), new File(entry.getLinkName()).toPath());
                        extracted++;
                    }
                    catch (Throwable e) {
                        skipped++;
                    }
                    continue;
                }

                try (OutputStream out = new FileOutputStream(target)) {
                    if (!copy(tar, out)) return failed(extracted, kept, skipped, "truncated entry: " + name);
                    extracted++;
                }
                catch (IOException e) {
                    skipped++;
                }
            }
        }
        catch (Throwable e) {
            return failed(extracted, kept, skipped, "tar read failed: " + e);
        }

        if (extracted == 0 && kept == 0) {
            // 空包或整包都读不出来：不写标记，下次再试。
            return failed(extracted, kept, skipped, "addon package has no usable entries");
        }

        if (!writeMarker(containerDir, version)) {
            return new Result(Status.FAILED, extracted, kept, skipped, "cannot write version marker");
        }
        return new Result(Status.INSTALLED, extracted, kept, skipped,
            "installed " + extracted + " file(s), kept " + kept + " existing, skipped " + skipped);
    }

    private static Result failed(int extracted, int kept, int skipped, String message) {
        return new Result(Status.FAILED, extracted, kept, skipped, message);
    }

    /**
     * 把 tar 里的条目名规整成相对容器的安全路径；不安全返回 null。
     * 允许前导 "./"（tar 打包常见），拒绝绝对路径、反斜杠、空段和 ".."。
     */
    static String normalizeEntryName(String name) {
        if (name == null) return null;
        if (name.indexOf('\0') >= 0) return null;
        String value = name.replace('\\', '/');
        while (value.startsWith("./")) value = value.substring(2);
        if (value.isEmpty() || value.equals(".")) return null;
        if (value.startsWith("/")) return null;

        String[] parts = value.split("/", -1);
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) return null;
            if (part.equals(".") || part.equals("..")) return null;
            if (builder.length() > 0) builder.append('/');
            builder.append(part);
        }
        return builder.toString();
    }

    private static boolean isInside(File base, File target) {
        try {
            String basePath = base.getCanonicalPath();
            String targetPath = target.getCanonicalPath();
            return targetPath.equals(basePath) || targetPath.startsWith(basePath + File.separator);
        }
        catch (IOException e) {
            return false;
        }
    }

    private static boolean copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER_SIZE];
        int count;
        while ((count = in.read(buffer)) != -1) {
            out.write(buffer, 0, count);
        }
        return true;
    }

    private static boolean writeMarker(File containerDir, String version) {
        File marker = markerFile(containerDir);
        File parent = marker.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
        try (OutputStream out = new FileOutputStream(marker)) {
            out.write(String.valueOf(version).getBytes(StandardCharsets.UTF_8));
            return true;
        }
        catch (IOException e) {
            return false;
        }
    }
}
