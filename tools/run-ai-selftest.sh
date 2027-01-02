#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
out="${1:-/tmp/winlator-ai-selftest-classes}"
rm -rf "$out"
mkdir -p "$out"

# Only pure-Java files are compiled here; Android-only classes stay out of this suite.
javac -encoding UTF-8 -d "$out" \
  "$root/app/src/main/java/com/winlator/ai/AiJson.java" \
  "$root/app/src/main/java/com/winlator/ai/AiLocalConfig.java" \
  "$root/app/src/main/java/com/winlator/ai/AiLogMonitor.java" \
  "$root/app/src/main/java/com/winlator/ai/AiChange.java" \
  "$root/app/src/main/java/com/winlator/ai/AiConfigSnapshot.java" \
  "$root/app/src/main/java/com/winlator/ai/AiDiagnosis.java" \
  "$root/app/src/main/java/com/winlator/ai/AiValidationException.java" \
  "$root/app/src/main/java/com/winlator/ai/AiRawEngine.java" \
  "$root/app/src/main/java/com/winlator/ai/AiStreamingEngine.java" \
  "$root/app/src/main/java/com/winlator/ai/LlamaBridge.java" \
  "$root/app/src/main/java/com/winlator/ai/AiChangeValidator.java" \
  "$root/app/src/main/java/com/winlator/ai/AiResponseParser.java" \
  "$root/app/src/main/java/com/winlator/ai/AiPromptBuilder.java" \
  "$root/app/src/main/java/com/winlator/ai/AiLogSanitizer.java" \
  "$root/app/src/main/java/com/winlator/ai/AiLocalRuleEngine.java" \
  "$root/app/src/main/java/com/winlator/ai/AiAnalysisCoordinator.java" \
  "$root/app/src/main/java/com/winlator/ai/AiBackupStore.java" \
  "$root/app/src/main/java/com/winlator/ai/AiHistory.java" \
  "$root/app/src/main/java/com/winlator/ai/AiBubbleState.java" \
  "$root/app/src/main/java/com/winlator/ai/AiSelfTest.java"

java -cp "$out" com.winlator.ai.AiSelfTest

python3 - "$root" <<'PY'
import glob
import os
import sys
import xml.etree.ElementTree as ET

root = sys.argv[1]
paths = [os.path.join(root, "app/src/main/AndroidManifest.xml")]
paths += glob.glob(os.path.join(root, "app/src/main/res/**/*.xml"), recursive=True)
for path in sorted(paths):
    ET.parse(path)
print(f"PASS XML well-formed files={len(paths)}")
PY
