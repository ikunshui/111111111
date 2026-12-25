package com.winlator.container;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 纯 Java 自检（不依赖 Android / JUnit）：
 *   javac -cp commons-compress.jar ContainerAddons.java ContainerAddonsSelfTest.java
 *   java  -cp .:commons-compress.jar com.winlator.container.ContainerAddonsSelfTest [repoRoot]
 *
 * 有 repoRoot 时顺带做结构检查（assets 约定、接线、无网络调用）。
 */
public final class ContainerAddonsSelfTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testNameNormalization();
        testExtractPolicy();
        testIdempotencyAndFailureModes();
        if (args.length > 0) testStructure(new File(args[0]));

        System.out.println("----");
        System.out.println("passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("OK   " + name);
        }
        else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }

    private static void testNameNormalization() {
        check("entry .wine/... accepted",
            ".wine/drive_c/windows/a/b.dll".equals(
                ContainerAddons.normalizeEntryName(".wine/drive_c/windows/a/b.dll")));
        check("leading ./ stripped",
            "x.dll".equals(ContainerAddons.normalizeEntryName("./x.dll")));
        check("backslash treated as separator",
            "a/b.dll".equals(ContainerAddons.normalizeEntryName("a\\b.dll")));
        check("dotdot rejected", ContainerAddons.normalizeEntryName("../evil.dll") == null);
        check("nested dotdot rejected", ContainerAddons.normalizeEntryName("a/../../b.dll") == null);
        check("absolute rejected", ContainerAddons.normalizeEntryName("/etc/passwd") == null);
        check("empty segment rejected", ContainerAddons.normalizeEntryName("a//b.dll") == null);
        check("dot segment rejected", ContainerAddons.normalizeEntryName("a/./b.dll") == null);
        check("root entry rejected", ContainerAddons.normalizeEntryName("./") == null);
        check("null rejected", ContainerAddons.normalizeEntryName(null) == null);
    }

    private static byte[] buildTar(String[][] entries, byte[][] contents) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(bytes)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU);
            for (int i = 0; i < entries.length; i++) {
                String name = entries[i][0];
                if (entries[i].length > 1 && "dir".equals(entries[i][1])) {
                    tar.putArchiveEntry(new TarArchiveEntry(name));
                    tar.closeArchiveEntry();
                    continue;
                }
                TarArchiveEntry entry = new TarArchiveEntry(name);
                entry.setSize(contents[i].length);
                tar.putArchiveEntry(entry);
                tar.write(contents[i]);
                tar.closeArchiveEntry();
            }
            tar.finish();
        }
        return bytes.toByteArray();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String read(File file) throws Exception {
        byte[] data = new byte[(int)file.length()];
        try (InputStream in = new FileInputStream(file)) {
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }

    private static void testExtractPolicy() throws Exception {
        File root = Files.createTempDirectory("addons").toFile();
        File containerDir = new File(root, "user-1");
        File existingDir = new File(containerDir, ".wine/drive_c/windows/system32");
        existingDir.mkdirs();
        File existing = new File(existingDir, "msvcp140.dll");
        try (FileOutputStream out = new FileOutputStream(existing)) { out.write(bytes("USER-VERSION")); }

        byte[] tar = buildTar(
            new String[][]{
                {".wine/", "dir"},
                {".wine/drive_c/windows/system32/msvcp140.dll"},
                {".wine/drive_c/windows/syswow64/msvcp140.dll"},
                {".wine/drive_c/windows/Fonts/simhei.ttf"},
                {"../escape.txt"}
            },
            new byte[][]{
                null,
                bytes("PACKAGE-VERSION"),
                bytes("PACKAGE-VERSION-64"),
                bytes("FONT-BYTES"),
                bytes("EVIL")
            });

        ContainerAddons.Result result = ContainerAddons.installIfNeeded(
            containerDir, () -> new ByteArrayInputStream(tar), ContainerAddons.VERSION);

        check("extract status INSTALLED", result.status == ContainerAddons.Status.INSTALLED);
        check("user file not overwritten", "USER-VERSION".equals(read(existing)));
        check("kept counter counts existing file", result.keptExisting == 1);
        check("extracted two new files", result.extracted == 2);
        check("traversal entry skipped", result.skipped >= 1
            && !new File(containerDir.getParentFile(), "escape.txt").exists());
        check("syswow64 dll extracted",
            new File(containerDir, ".wine/drive_c/windows/syswow64/msvcp140.dll").isFile());
        check("font extracted",
            new File(containerDir, ".wine/drive_c/windows/Fonts/simhei.ttf").isFile());
        check("marker written with version",
            ContainerAddons.VERSION.equals(read(ContainerAddons.markerFile(containerDir)).trim()));
        check("isUpToDate true after install",
            ContainerAddons.isUpToDate(containerDir, ContainerAddons.VERSION));
        deleteRecursively(root);
    }

    private static void testIdempotencyAndFailureModes() throws Exception {
        File root = Files.createTempDirectory("addons2").toFile();
        File containerDir = new File(root, "user-2");
        new File(containerDir, ".wine").mkdirs();

        byte[] tar = buildTar(
            new String[][]{ {".wine/drive_c/windows/OpenAL32.dll"} },
            new byte[][]{ bytes("OAL") });

        ContainerAddons.Result first = ContainerAddons.installIfNeeded(
            containerDir, () -> new ByteArrayInputStream(tar), ContainerAddons.VERSION);
        check("first install INSTALLED", first.status == ContainerAddons.Status.INSTALLED);

        // 第二次：标记命中，必须完全不做解压。
        ContainerAddons.Result second = ContainerAddons.installIfNeeded(
            containerDir, () -> new ByteArrayInputStream(tar), ContainerAddons.VERSION);
        check("second install UP_TO_DATE", second.status == ContainerAddons.Status.UP_TO_DATE
            && second.extracted == 0);

        // 版本号变了才重新解压，且仍然不覆盖已有文件。
        ContainerAddons.Result third = ContainerAddons.installIfNeeded(
            containerDir, () -> new ByteArrayInputStream(tar), "2");
        check("version bump re-checks and keeps existing files",
            third.status == ContainerAddons.Status.INSTALLED && third.keptExisting == 1 && third.extracted == 0);

        // 包不存在。
        File missingDir = new File(root, "user-3");
        new File(missingDir, ".wine").mkdirs();
        ContainerAddons.Result missing = ContainerAddons.installIfNeeded(
            missingDir, () -> null, ContainerAddons.VERSION);
        check("missing package -> MISSING", missing.status == ContainerAddons.Status.MISSING);

        // 包损坏：不写标记，容器目录本身也不该丢。
        File brokenDir = new File(root, "user-4");
        new File(brokenDir, ".wine").mkdirs();
        ContainerAddons.Result broken = ContainerAddons.installIfNeeded(
            brokenDir, () -> new ByteArrayInputStream(bytes("not a tar")), ContainerAddons.VERSION);
        check("broken package -> FAILED", broken.status == ContainerAddons.Status.FAILED);
        check("failed install leaves no marker",
            !ContainerAddons.markerFile(brokenDir).exists());
        check("container dir still exists", brokenDir.isDirectory());

        // 空 tar：没有可用条目，同样不写标记。
        File emptyDir = new File(root, "user-5");
        new File(emptyDir, ".wine").mkdirs();
        byte[] emptyTar = buildTar(new String[0][], new byte[0][]);
        ContainerAddons.Result empty = ContainerAddons.installIfNeeded(
            emptyDir, () -> new ByteArrayInputStream(emptyTar), ContainerAddons.VERSION);
        check("empty package -> FAILED", empty.status == ContainerAddons.Status.FAILED
            && !ContainerAddons.markerFile(emptyDir).exists());

        deleteRecursively(root);
    }

    private static void testStructure(File repoRoot) throws Exception {
        File base = new File(repoRoot, "app/src/main/java/com/winlator");
        File manager = new File(base, "container/ContainerManager.java");
        File core = new File(base, "container/ContainerAddons.java");
        File glue = new File(base, "container/ContainerAddonsAndroid.java");
        File activity = new File(base, "XServerDisplayActivity.java");

        check("ContainerManager.java exists", manager.isFile());
        check("ContainerAddons.java exists", core.isFile());
        check("ContainerAddonsAndroid.java exists", glue.isFile());

        if (manager.isFile()) {
            String text = read(manager);
            check("ContainerManager calls addon installer",
                text.contains("ContainerAddonsAndroid.installIfNeeded(context, containerDir)"));
        }
        if (glue.isFile()) {
            String text = read(glue);
            check("glue points at assets/container_addons.tzst via constant",
                text.contains("ContainerAddons.ASSET"));
            check("glue swallows failures", text.contains("catch (Throwable"));
        }
        if (core.isFile()) {
            String text = read(core);
            check("addon asset name is container_addons.tzst",
                text.contains("\"container_addons.tzst\""));
            check("core has no Android import", !text.contains("import android."));
            check("core has no network code",
                !text.contains("http://") && !text.contains("https://")
                    && !text.contains("java.net.") && !text.contains("okhttp"));
            check("core skips existing files", text.contains("if (target.exists())"));
            check("core writes version marker", text.contains("writeMarker("));
        }
        if (activity.isFile()) {
            String text = read(activity);
            check("launch-time idempotent retry wired",
                text.contains("ContainerAddonsAndroid.installIfNeeded(this, container.getRootDir())"));
        }
    }

    private static void deleteRecursively(File file) {
        if (file == null) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }
}
