#!/usr/bin/env bash
# AVD 가 만들어진 직후 · 에뮬레이터가 뜨기 전에 실행된다 (android-emulator-runner 의 pre-emulator-launch-script).
#
# 왜: Android 에뮬레이터 기본값(hw.keyboard=yes)은 하드웨어 키보드가 있다고 보고 소프트 키보드를 띄우지 않는다.
#     그런데 Maestro 의 hideKeyboard 는 '뒤로가기(input keyevent 4)'를 보내므로, 소프트 키보드가 없을 때
#     hideKeyboard 를 쓰면 화면이 뒤로 넘어가 버린다. hw.keyboard=no 로 소프트 키보드가 뜨게 맞춰
#     플로우의 "입력 → hideKeyboard → 다음" 순서를 항상 같게 만든다.
set -uo pipefail

found=0
for cfg in "$HOME"/.android/avd/*.avd/config.ini; do
  [ -f "$cfg" ] || continue
  found=1
  if grep -q '^hw.keyboard=' "$cfg"; then
    sed -i 's/^hw.keyboard=.*/hw.keyboard=no/' "$cfg"
  else
    echo 'hw.keyboard=no' >> "$cfg"
  fi
  if grep -q '^hw.mainKeys=' "$cfg"; then
    sed -i 's/^hw.mainKeys=.*/hw.mainKeys=no/' "$cfg"
  else
    echo 'hw.mainKeys=no' >> "$cfg"
  fi
  echo "[avd-prep] $(basename "$cfg"): $(grep -E '^hw\.(keyboard|mainKeys)=' "$cfg" | tr '\n' ' ')"
done

if [ "$found" = "0" ]; then
  echo "[avd-prep] AVD config.ini 를 찾지 못했습니다 ($HOME/.android/avd)" >&2
  exit 0
fi
