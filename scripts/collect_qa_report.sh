#!/usr/bin/env bash
# NOX 가상 태블릿 QA 결과 수집기
#  - artifacts/qa/ 의 results.tsv · junit/*.xml · logcat.txt · device.txt · screenshots/ 를 모아 qa-summary.md 생성
#  - logcat 에서 FATAL EXCEPTION · AndroidRuntime · ANR · LiquidGlass(AGSL) 경고를 추출
#  - 비밀값(API 키·비밀번호) 흔적은 먼저 redact_secrets.py 로 지운 뒤 요약에만 사용한다
set -uo pipefail

OUT="${1:-artifacts/qa}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SUMMARY="$OUT/qa-summary.md"
LOGCAT="$OUT/logcat.txt"
DEVICE="$OUT/device.txt"
RESULTS="$OUT/results.tsv"

mkdir -p "$OUT"

if [ -f "$ROOT/scripts/redact_secrets.py" ]; then
  python3 "$ROOT/scripts/redact_secrets.py" "$OUT" >/dev/null 2>&1 || true
fi

getv() { # key file
  [ -f "$2" ] || return 0
  grep -m1 "^$1=" "$2" 2>/dev/null | cut -d= -f2- | tr -d '\r'
}

KEY_PRESENT="$(getv api_key_present "$DEVICE")"
ACCOUNT_MODE="$(getv qa_account "$DEVICE")"

{
  echo "# NOX 가상 태블릿 자동 QA 결과"
  echo
  echo "- 실행 시각(UTC): $(getv date_utc "$DEVICE")"
  echo "- 앱: NOX $(getv app_version "$DEVICE") · APK 소스: $(getv apk_source "$DEVICE") · 크기: $(getv apk_bytes "$DEVICE") bytes · QA APK ABI: $(getv qa_abis "$DEVICE")"
  echo "- 가상 태블릿: $(getv device_model "$DEVICE") · Android $(getv android_release "$DEVICE") (API $(getv sdk "$DEVICE")) · ABI [$(getv abi_list "$DEVICE")] · $(getv wm_size "$DEVICE") · $(getv wm_density "$DEVICE")"
  if [ "$KEY_PRESENT" = "true" ]; then
    echo "- Gemini API 키: 있음 (GitHub Secret 에서 런타임 주입 · 값은 로그/스크린샷에 남기지 않음)"
  else
    echo "- Gemini API 키: 없음 → AI 시나리오(03·04) 건너뜀"
  fi
  if [ "$ACCOUNT_MODE" = "secret" ]; then
    echo "- QA 계정: 저장소 Secret(NOX_QA_EMAIL) 계정으로 로그인"
  else
    echo "- QA 계정: 실행마다 일회용 계정(nox-qa-<run>-…@nox-qa.test) 자동 회원가입"
  fi
  echo
  echo "## 플로우 결과"
  echo
  echo "| 플로우 | 결과 | 시간 | 비고 |"
  echo "|---|---|---|---|"
  if [ -f "$RESULTS" ]; then
    while IFS=$'\t' read -r id label status secs note; do
      [ -z "${id:-}" ] && continue
      case "$status" in
        PASS) mark="✅ PASS" ;;
        FAIL) mark="❌ FAIL" ;;
        SKIP) mark="⏭️ SKIP" ;;
        *) mark="$status" ;;
      esac
      echo "| \`$id\` $label | $mark | ${secs:-0}s | ${note:-} |"
    done < "$RESULTS"
  else
    echo "| - | 결과 파일 없음 | - | - |"
  fi
  echo

  if ls "$OUT"/junit/*.xml >/dev/null 2>&1; then
    echo "## JUnit 요약"
    echo
    python3 - "$OUT" <<'PY'
import glob
import sys
import xml.etree.ElementTree as ET

out = sys.argv[1]
for f in sorted(glob.glob(out + "/junit/*.xml")):
    try:
        root = ET.parse(f).getroot()
    except Exception as exc:  # noqa: BLE001
        print(f"- {f.split('/')[-1]}: 파싱 실패 ({type(exc).__name__})")
        continue
    suites = root.findall(".//testsuite") or ([root] if root.tag == "testsuite" else [])
    for s in suites:
        name = s.get("name", f.split("/")[-1])
        print(f"- {name}: tests={s.get('tests', '?')} failures={s.get('failures', '0')} errors={s.get('errors', '0')} skipped={s.get('skipped', '0')}")
        for tc in s.findall("testcase"):
            for bad in list(tc.findall("failure")) + list(tc.findall("error")):
                lines = (bad.get("message") or bad.text or "").strip().splitlines()
                if lines:
                    print(f"  - 실패 단계: {tc.get('name', '?')} → {lines[0][:240]}")
PY
    echo
  fi

  echo "## 크래시 · 치명 로그 (logcat)"
  echo
  if [ -f "$LOGCAT" ]; then
    FATAL=$(grep -c "FATAL EXCEPTION" "$LOGCAT" 2>/dev/null || true)
    ANR=$(grep -c "ANR in com.nexus.agent" "$LOGCAT" 2>/dev/null || true)
    DIED=$(grep -cE "Process com\.nexus\.agent[^ ]*( |.*)?(has )?died" "$LOGCAT" 2>/dev/null || true)
    ART=$(grep -c "AndroidRuntime" "$LOGCAT" 2>/dev/null || true)
    echo "- FATAL EXCEPTION: ${FATAL:-0}건 · AndroidRuntime 줄: ${ART:-0}건 · 앱 ANR: ${ANR:-0}건 · 프로세스 사망: ${DIED:-0}건"
    if [ "${FATAL:-0}" != "0" ]; then
      echo
      echo '```'
      grep -n -A 18 "FATAL EXCEPTION" "$LOGCAT" | head -n 140 | cut -c1-400
      echo '```'
    fi
    if [ "${ANR:-0}" != "0" ]; then
      echo
      echo '```'
      grep -n -A 8 "ANR in com.nexus.agent" "$LOGCAT" | head -n 48 | cut -c1-400
      echo '```'
    fi
  else
    echo "- logcat 없음"
  fi
  echo

  echo "## 경고 로그 (LiquidGlass · AGSL 셰이더 · 렌더)"
  echo
  if [ -f "$LOGCAT" ]; then
    LG_COUNT=$(grep -ci "liquidglass" "$LOGCAT" 2>/dev/null || true)
    echo "- LiquidGlass 관련 로그: ${LG_COUNT:-0}건"
    if [ "${LG_COUNT:-0}" != "0" ]; then
      echo
      echo '```'
      grep -i "liquidglass" "$LOGCAT" | head -n 20 | cut -c1-320
      echo '```'
    fi
    SH=$(grep -iE "RuntimeShader|AGSL|SkSL|ShaderCompile|RenderEffect" "$LOGCAT" 2>/dev/null | grep -iE "error|fail|exception|warn" | head -n 12 || true)
    if [ -n "$SH" ]; then
      echo
      echo "### 셰이더(AGSL) 관련 경고"
      echo '```'
      printf '%s\n' "$SH" | cut -c1-320
      echo '```'
    fi
    CE=$(grep -iE "FATAL EXCEPTION|Compose|IllegalStateException|OutOfMemoryError" "$LOGCAT" 2>/dev/null | grep -i "com.nexus.agent" | head -n 12 || true)
    if [ -n "$CE" ]; then
      echo
      echo "### 앱 예외/Compose 관련"
      echo '```'
      printf '%s\n' "$CE" | cut -c1-320
      echo '```'
    fi
  else
    echo "- logcat 없음"
  fi
  echo

  if [ -f "$OUT/app_last_crash.txt" ]; then
    echo "## 앱 자체 크래시 파일 (files/last_crash.txt)"
    echo '```'
    head -n 40 "$OUT/app_last_crash.txt" | cut -c1-320
    echo '```'
    echo
  fi

  echo "## 스크린샷"
  echo
  if ls "$OUT"/screenshots/*.png >/dev/null 2>&1; then
    for f in "$OUT"/screenshots/*.png; do echo "- \`screenshots/$(basename "$f")\`"; done
  else
    echo "- 스크린샷 없음"
  fi
  echo
  echo "## 산출물"
  echo
  echo "- \`qa-summary.md\`(이 문서) · \`device.txt\` · \`install.log\` · \`logcat.txt\` · \`results.tsv\` · \`junit/*.xml\` · \`flows/*.log\`(Maestro 콘솔 출력) · \`screenshots/*.png\` · \`maestro/\`(Maestro 원본 번들: 실패 스크린샷·화면 계층 덤프)"
  echo
  echo "> 정직 고지: 이 리포트는 x86_64 Android 에뮬레이터에서 실제 실행한 결과다. 기기 하드웨어(카메라·마이크·실제 GPU)가 필요한 기능(얼굴인식·시선 마우스·손 제스처·음성 통화·음성인식)은 이 키트가 다루지 않는다."
  echo "> APK 소스가 release 가 아닌 build 인 경우: 1.0.115 릴리스 APK 는 arm64-v8a/armeabi-v7a 만 담고 있어 x86_64 에뮬레이터에 설치되지 않으므로, 같은 커밋 소스에서 에뮬레이터용으로 ABI(x86_64)만 바꿔 빌드한 APK 를 사용했다(앱 코드·버전 변경 없음)."
} > "$SUMMARY"

echo "[nox-qa] qa-summary.md 생성: $SUMMARY"
cat "$SUMMARY"
