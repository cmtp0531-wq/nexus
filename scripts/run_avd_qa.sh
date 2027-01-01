#!/usr/bin/env bash
# NOX 가상 태블릿(AVD) 자동 QA 실행기
#  - reactivecircus/android-emulator-runner 가 에뮬레이터를 부팅한 뒤 이 스크립트를 호출한다.
#  - APK 설치 → logcat 수집 → Maestro 플로우 순차 실행 → 스크린샷·리포트 수집 → qa-summary.md 생성
#  - 종료 코드: 실행한 플로우 중 하나라도 실패하면 1 (산출물은 항상 artifacts/qa/ 에 남긴다)
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/artifacts/qa"
APK="${NOX_QA_APK:-$ROOT/apk/NEXUS-qa.apk}"
MAESTRO="${MAESTRO_BIN:-$HOME/.maestro/bin/maestro}"
PKG="com.nexus.agent"
RESULTS="$OUT/results.tsv"

mkdir -p "$OUT/junit" "$OUT/maestro" "$OUT/screenshots" "$OUT/flows"
: > "$RESULTS"

say() { echo "[nox-qa] $*"; }

# ── 0) 민감값 마스킹 ─────────────────────────────────────────────────────────
mask_value() { if [ -n "${1:-}" ]; then echo "::add-mask::$1"; fi; }
mask_value "${NOX_TEST_GEMINI_API_KEY:-}"
mask_value "${NOX_QA_PASSWORD:-}"

# QA 계정: 전용 시크릿(NOX_QA_EMAIL·NOX_QA_PASSWORD)이 있으면 로그인, 없으면 실행마다 일회용 계정을 회원가입으로 만든다.
QA_EMAIL="${NOX_QA_EMAIL:-}"
QA_PASSWORD="${NOX_QA_PASSWORD:-}"
QA_SIGNUP="false"
QA_ACCOUNT_MODE="secret"
LOGIN_FLOW="00a-login.yaml"
if [ -z "$QA_EMAIL" ] || [ -z "$QA_PASSWORD" ]; then
  RAND_A="$(python3 -c 'import secrets;print(secrets.token_hex(3))')"
  RAND_B="$(python3 -c 'import secrets;print(secrets.token_hex(4))')"
  QA_EMAIL="nox-qa-${GITHUB_RUN_ID:-local}-${RAND_A}@nox-qa.test"
  QA_PASSWORD="NoxQa${RAND_A}${RAND_B}7k"
  QA_SIGNUP="true"
  QA_ACCOUNT_MODE="disposable"
  LOGIN_FLOW="00b-signup.yaml"
fi
export NOX_QA_ACTIVE_PASSWORD="$QA_PASSWORD"   # redact_secrets.py 가 읽는다
mask_value "$QA_PASSWORD"

API_KEY_PRESENT="false"
if [ -n "${NOX_TEST_GEMINI_API_KEY:-}" ]; then API_KEY_PRESENT="true"; fi

# ── 1) 기기 정보 ─────────────────────────────────────────────────────────────
{
  echo "date_utc=$(date -u +%FT%TZ)"
  echo "apk=$(basename "$APK")"
  echo "apk_bytes=$(stat -c %s "$APK" 2>/dev/null || echo 0)"
  echo "apk_source=${NOX_QA_APK_SOURCE:-unknown}"
  echo "app_version=${NOX_QA_VERSION:-unknown}"
  echo "qa_abis=${NOX_QA_ABIS:-unknown}"
  echo "api_key_present=$API_KEY_PRESENT"
  echo "qa_account=$QA_ACCOUNT_MODE"
  echo "device_model=$(adb shell getprop ro.product.model 2>/dev/null | tr -d '\r')"
  echo "android_release=$(adb shell getprop ro.build.version.release 2>/dev/null | tr -d '\r')"
  echo "sdk=$(adb shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r')"
  echo "abi_list=$(adb shell getprop ro.product.cpu.abilist 2>/dev/null | tr -d '\r')"
  echo "wm_size=$(adb shell wm size 2>/dev/null | tr -d '\r')"
  echo "wm_density=$(adb shell wm density 2>/dev/null | tr -d '\r')"
} > "$OUT/device.txt"
sed 's/^/  /' "$OUT/device.txt"

# 화면 켜짐 유지 · 잠금 해제
adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true

# ── 2) APK 설치 ──────────────────────────────────────────────────────────────
adb uninstall "$PKG" >/dev/null 2>&1 || true
adb install -r -g "$APK" > "$OUT/install.log" 2>&1
INSTALL_RC=$?
if [ "$INSTALL_RC" -ne 0 ] || ! adb shell pm list packages 2>/dev/null | grep -q "package:$PKG"; then
  say "APK 설치 실패 (rc=$INSTALL_RC)"
  cat "$OUT/install.log"
  printf 'setup\tAPK 설치\tFAIL\t0\t설치 실패 — install.log 확인 (ABI 불일치 등)\n' >> "$RESULTS"
  bash "$ROOT/scripts/collect_qa_report.sh" "$OUT" || true
  exit 1
fi
say "APK 설치 성공: $(basename "$APK") ($(stat -c %s "$APK" 2>/dev/null || echo 0) bytes)"

# ── 3) logcat 수집 시작 ──────────────────────────────────────────────────────
adb logcat -c >/dev/null 2>&1 || true
adb logcat -v threadtime > "$OUT/logcat.txt" 2>&1 &
LOGCAT_PID=$!

# ── 4) 플로우 실행 도우미 ────────────────────────────────────────────────────
run_flow() {   # id  file  label
  local id="$1" file="$2" label="$3"
  local junit="$OUT/junit/${id}.xml"
  local log="$OUT/flows/${id}.log"
  local t0 t1 rc secs
  say "▶ ${id} · ${label}"
  t0=$(date +%s)
  # 플로우마다 별도 출력 폴더 (Maestro 가 실행 시작 시 폴더를 비울 수 있어 서로 덮어쓰지 않게)
  "$MAESTRO" test \
    --test-output-dir "$OUT/maestro/${id}" \
    --format junit --output "$junit" \
    -e NOX_TEST_GEMINI_API_KEY="${NOX_TEST_GEMINI_API_KEY:-}" \
    -e NOX_QA_EMAIL="$QA_EMAIL" \
    -e NOX_QA_PASSWORD="$QA_PASSWORD" \
    "$ROOT/maestro/$file" > "$log" 2>&1
  rc=$?
  t1=$(date +%s)
  secs=$((t1 - t0))
  if [ "$rc" -eq 0 ]; then
    say "  ✔ ${id} 통과 (${secs}s)"
    printf '%s\t%s\tPASS\t%s\t\n' "$id" "$label" "$secs" >> "$RESULTS"
  else
    say "  ✘ ${id} 실패 (rc=${rc}, ${secs}s) — ${log}"
    printf '%s\t%s\tFAIL\t%s\tMaestro 종료코드 %s\n' "$id" "$label" "$secs" "$rc" >> "$RESULTS"
  fi
  return "$rc"
}

skip_flow() {  # id label reason
  say "… $1 건너뜀 — $3"
  printf '%s\t%s\tSKIP\t0\t%s\n' "$1" "$2" "$3" >> "$RESULTS"
}

FAILED=0

# 01 홈 스모크 (첫 실행 · clearState)
run_flow "01-smoke-home" "01-smoke-home.yaml" "홈 스모크" || FAILED=1

# 00 로그인/회원가입
LOGIN_OK=0
if run_flow "00-${QA_ACCOUNT_MODE}" "$LOGIN_FLOW" "QA 계정 로그인/회원가입"; then LOGIN_OK=1; fi

# 02 설정 화면 (로그인 필요 — 1.0.66+ 게스트는 설정 잠김)
if [ "$LOGIN_OK" = "1" ]; then
  run_flow "02-settings-contrast" "02-settings-contrast.yaml" "설정 화면 대비·레이아웃" || FAILED=1
else
  skip_flow "02-settings-contrast" "설정 화면 대비·레이아웃" "로그인 실패로 건너뜀 (게스트는 설정 화면이 잠김)"
fi

# 03·04 AI 시나리오 (Gemini 키가 Secret 으로 있을 때만)
AI_ALLOWED=0
if [ "$API_KEY_PRESENT" = "true" ] && [ "${NOX_QA_RUN_AI:-auto}" != "never" ]; then AI_ALLOWED=1; fi
if [ "$AI_ALLOWED" = "1" ]; then
  if [ "$LOGIN_OK" = "1" ]; then
    run_flow "03-inject-key-and-writing-box" "03-inject-key-and-writing-box.yaml" "API 키 주입 + 1000자 글쓰기 박스" || FAILED=1
    # 03 이 중간에서 실패해도(예: 글쓰기 박스 미표시) 04 는 이어서 실행해 삭제·부활까지 점검한다
    run_flow "04-topic-shift-and-delete" "04-topic-shift-and-delete.yaml" "화제 전환 + 대화방 삭제·부활 확인" || FAILED=1
  else
    skip_flow "03-inject-key-and-writing-box" "API 키 주입 + 1000자 글쓰기 박스" "로그인 실패로 건너뜀"
    skip_flow "04-topic-shift-and-delete" "화제 전환 + 대화방 삭제·부활 확인" "로그인 실패로 건너뜀"
  fi
else
  REASON="NOX_TEST_GEMINI_API_KEY Secret 없음(또는 run_ai_flows=never)"
  skip_flow "03-inject-key-and-writing-box" "API 키 주입 + 1000자 글쓰기 박스" "$REASON"
  skip_flow "04-topic-shift-and-delete" "화제 전환 + 대화방 삭제·부활 확인" "$REASON"
fi

# ── 5) 수집 마무리 ───────────────────────────────────────────────────────────
kill "$LOGCAT_PID" >/dev/null 2>&1 || true
wait "$LOGCAT_PID" 2>/dev/null || true

# takeScreenshot 결과 모으기: Maestro 는 <test-output-dir>/... 의 takeScreenshot 폴더에 <이름>.png 로 저장한다
find "$OUT/maestro" -type f -name '*.png' 2>/dev/null | while IFS= read -r f; do
  cp "$f" "$OUT/screenshots/$(basename "$f")" 2>/dev/null || true
done

# 앱 자체 크래시 파일 (adb root 가능한 google_apis 이미지에서만 읽힌다)
adb root >/dev/null 2>&1 || true
sleep 1
adb shell cat "/data/data/$PKG/files/last_crash.txt" > "$OUT/app_last_crash.txt" 2>/dev/null || true
if [ ! -s "$OUT/app_last_crash.txt" ]; then rm -f "$OUT/app_last_crash.txt"; fi

# 리포트 생성 (내부에서 비밀값 흔적 제거 후 요약)
bash "$ROOT/scripts/collect_qa_report.sh" "$OUT" || true

if [ "$FAILED" -ne 0 ]; then
  say "실패한 플로우가 있습니다 — artifacts/qa/qa-summary.md 확인"
  exit 1
fi
say "실행한 모든 플로우 통과"
exit 0
