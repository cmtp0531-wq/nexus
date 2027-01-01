#!/usr/bin/env bash
# 에뮬레이터 러너(android-emulator-runner)에 넘길 태블릿 AVD 프로필을 SDK 장치 목록에서 고른다.
# 결과: GITHUB_OUTPUT 에 profile=<이름>
set -uo pipefail

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
AVDMANAGER=""
for c in \
  "$SDK/cmdline-tools/latest/bin/avdmanager" \
  "$SDK/cmdline-tools/bin/avdmanager" \
  "$SDK/tools/bin/avdmanager"; do
  if [ -x "$c" ]; then AVDMANAGER="$c"; break; fi
done
if [ -z "$AVDMANAGER" ]; then AVDMANAGER="$(command -v avdmanager || true)"; fi

LIST=""
if [ -n "$AVDMANAGER" ]; then
  LIST="$("$AVDMANAGER" list device 2>/dev/null || true)"
fi

PICK=""
for cand in "pixel_tablet" "medium_tablet" "10.1in WXGA (Tablet)" "Nexus 10" "pixel_c"; do
  if printf '%s\n' "$LIST" | grep -qF "or \"$cand\""; then
    PICK="$cand"
    break
  fi
done
if [ -z "$PICK" ]; then
  echo "장치 목록에서 태블릿 프로필을 찾지 못해 pixel_tablet 로 진행합니다" >&2
  PICK="pixel_tablet"
fi

echo "선택한 AVD 프로필: $PICK" >&2
echo "profile=$PICK" >> "${GITHUB_OUTPUT:-/dev/null}"
