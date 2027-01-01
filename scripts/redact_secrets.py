#!/usr/bin/env python3
"""QA 산출물(로그·JSON·XML·md·tsv)에서 비밀값 흔적을 지운다.

- 환경변수 NOX_TEST_GEMINI_API_KEY / NOX_QA_PASSWORD / NOX_QA_ACTIVE_PASSWORD 값을 *** 로 치환
- 혹시 남은 Google API 키 형태(AIza...)도 AIza*** 로 치환
"""
import os
import re
import sys

root = sys.argv[1] if len(sys.argv) > 1 else "artifacts/qa"

secrets = []
for name in ("NOX_TEST_GEMINI_API_KEY", "NOX_QA_PASSWORD", "NOX_QA_ACTIVE_PASSWORD"):
    v = (os.environ.get(name) or "").strip()
    if len(v) >= 6:
        secrets.append(v)
secrets = sorted(set(secrets), key=len, reverse=True)

key_pattern = re.compile(r"AIza[0-9A-Za-z_\-]{20,}")
TEXT_EXT = (".log", ".txt", ".json", ".xml", ".md", ".tsv", ".yaml", ".yml", ".html", ".csv")

changed = 0
for dirpath, _dirs, files in os.walk(root):
    for name in files:
        if not name.lower().endswith(TEXT_EXT):
            continue
        p = os.path.join(dirpath, name)
        try:
            with open(p, "r", encoding="utf-8", errors="ignore") as fh:
                text = fh.read()
        except Exception:
            continue
        original = text
        for s in secrets:
            text = text.replace(s, "***")
        text = key_pattern.sub("AIza***", text)
        if text != original:
            try:
                with open(p, "w", encoding="utf-8") as fh:
                    fh.write(text)
                changed += 1
            except Exception:
                pass

print(f"[redact] 비밀값 흔적 제거: {changed}개 파일")
