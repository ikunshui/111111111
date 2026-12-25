# container_addons —— 新建容器自动预装的本地运行库包

## 它做什么

新建容器、解压完 `container_pattern.tzst` 之后，应用会尝试把
`app/src/main/assets/container_addons.tzst` 解压到该容器根目录（也就是含 `.wine` 的那个目录），
从而一开箱就带上 VC++ 运行库、d3dx9/d3dcompiler、OpenAL 和中文字体。

整条链路**只读本地文件**，没有任何联网下载。

## 包内布局

条目路径相对容器根目录，最少包含下面这些（文件由你自己准备）：

```
.wine/drive_c/windows/system32/      # 64 位 / 32 位通用位置
.wine/drive_c/windows/syswow64/      # 32 位进程实际读这里
.wine/drive_c/windows/Fonts/         # 中文字体
```

建议放的文件：

| 类别 | 放哪里 | 例子 |
|---|---|---|
| VC++ 2015-2022 (x64) | `system32/` | `msvcp140.dll` `vcruntime140.dll` `vcruntime140_1.dll` `msvcp140_1.dll` `msvcp140_2.dll` `concrt140.dll` |
| VC++ 2015-2022 (x86) | `syswow64/` | 同名文件 |
| D3DX9 | `system32/`、`syswow64/` | `d3dx9_24.dll` … `d3dx9_43.dll` |
| D3DCompiler | `system32/`、`syswow64/` | `d3dcompiler_43.dll` `d3dcompiler_47.dll` |
| OpenAL | `system32/`、`syswow64/` | `OpenAL32.dll` `wrap_oal.dll` |
| 中文字体 | `Fonts/` | `simhei.ttf` `simsun.ttc` `msyh.ttc` |

## 打包

```bash
# staging 目录里先摆好 .wine/drive_c/windows/... 的目录结构
tools/container_addons/pack.sh <staging_dir>
# 默认输出到 app/src/main/assets/container_addons.tzst
```

打包就是 `tar --zstd -cf ... -C <staging_dir> .wine`，没有别的步骤。
打包前请自己确认文件来源合法、只来自本机。

## 行为约定

- **幂等**：解压成功后写 `.wine/.container_addons`（内容 = `ContainerAddons.VERSION`）。
  下次看到同版本标记就直接跳过，连解压都不做。
- **不覆盖**：目标文件已存在就保留原文件并计数，所以用户手动替换过的 DLL 不会被盖掉。
- **失败不阻塞**：包不存在、包损坏、条目非法都只记一行日志，容器照常创建；
  只有解压出至少一个文件时才会写标记，失败下次再试。
- **路径安全**：绝对路径、`..`、空段一律跳过，不会写到容器目录外。
- **何时重新装**：改了包内容就递增 `ContainerAddons.VERSION`。
- **老容器**：启动时会再调一次同样的幂等安装（`XServerDisplayActivity.setupWineSystemFiles`），
  所以把包塞进 APK 后，已有容器也能在下次启动时补装。

## 自检

```bash
# 需要 commons-compress（tar 读取），不需要 Android SDK / gradle
javac -cp commons-compress.jar \
  app/src/main/java/com/winlator/container/ContainerAddons.java \
  app/src/main/java/com/winlator/container/ContainerAddonsSelfTest.java
java -cp .:commons-compress.jar com.winlator.container.ContainerAddonsSelfTest .
```

`ContainerAddonsSelfTest` 覆盖：条目路径规整、解压与跳过已有文件、标记幂等、缺失/损坏/空包、
以及结构检查（assets 约定名、接线、核心类不含 Android 导入和网络调用）。
