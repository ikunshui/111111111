#!/usr/bin/env bash
# 把本地准备好的运行库目录打包成 assets/container_addons.tzst。
# 只打包、不下载：待打包的文件必须已经在本机。
#
# 用法: tools/container_addons/pack.sh <staging_dir> [output]
#   staging_dir 下必须有 .wine/drive_c/windows/{system32,syswow64,Fonts}/...
set -euo pipefail

src="${1:?usage: pack.sh <staging_dir> [output]}"
out="${2:-app/src/main/assets/container_addons.tzst}"

if [ ! -d "$src/.wine/drive_c/windows" ]; then
  echo "error: $src/.wine/drive_c/windows 不存在（包必须相对容器根目录布局）" >&2
  exit 1
fi

rm -f "$out"
tar --zstd -cf "$out" -C "$src" .wine
echo "wrote $out ($(du -h "$out" | cut -f1))"
