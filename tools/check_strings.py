#!/usr/bin/env python3
"""提交前自检：Android 字符串资源里的单引号必须转义，否则 aapt2 报
"Invalid unicode escape sequence" 直接编译失败（已经踩过两次）。

用法：python3 tools/check_strings.py   # 有问题返回码 1
"""
import glob
import io
import re
import sys

bad = []
for path in sorted(glob.glob('app/src/main/res/values*/*.xml')):
    text = io.open(path, encoding='utf-8').read()
    for match in re.finditer(r'<string [^>]*?(?:name="(.*?)")?[^>]*>(.*?)</string>', text, re.S):
        name, body = match.group(1) or '?', match.group(2)
        if re.search(r"(?<!\\)'", body):
            bad.append((path, name))

for path, name in bad:
    print('UNESCAPED_APOSTROPHE %s %s' % (path, name))
print('checked, problems=%d' % len(bad))
sys.exit(1 if bad else 0)
