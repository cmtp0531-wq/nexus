# NOX 작업공간 (1.0.21 — Claude 앱 스타일 정리)

## 화면 구조
- **홈**: 최소 헤더(☰ 메뉴 · 모델 선택 · ＋ 새 대화) + 중앙 눈 캐릭터 + 입력창. 1.0.20의 상단 작업공간 칩 7개는 없앴습니다.
- **왼쪽 사이드바**: 새 대화 · 작업공간(코딩 작업실 · 아티팩트 보관함 · 라이브 카메라 · 원격 조종) · 대화 목록 · 설정.
- **입력창 왼쪽 `＋` 도구 시트**: 같은 작업공간 4개를 2×2 타일로 표시합니다.
- **정리·제거한 것**: 미완성이던 이미지 제작(생성 엔진 미연결), 도달 불가능했던 중복 REMOTE 분기, 홈과 겹치던 일반 채팅·AI 비서 별도 화면.

## 작업공간
- **코딩 작업실**: HTML/CSS/JS/SVG 소스를 편집하고 앱 내부(`filesDir/nexus_artifacts`)에 저장한 뒤 내장 WebView로 바로 실행합니다. 파일 열기로 기존 파일을 불러옵니다.
- **아티팩트 보관함**: 저장된 아티팩트 목록(이름·종류·용량·시각)에서 미리보기·편집·삭제를 합니다. 빈 상태에서는 코딩 작업실로 가는 버튼을 보여 줍니다.
- **채팅 속 Artifact 카드**: NOX 답변의 ``` 코드 블록(html·js·svg·css 등)이 말풍선 안 카드로 열리고 `미리보기`(아티팩트 보관함에서 실행) / `편집`(코딩 작업실에서 편집기+실행 결과)으로 이어집니다. 코드를 열면 `nexus_artifacts`에 저장됩니다.
- **라이브 카메라**: 후면 카메라 미리보기 + 기기 내 ML Kit 이미지 라벨링(최대 5개, 신뢰도 62% 이상), 인식 결과를 NOX 비서에 질문, 사진을 `nexus_artifacts/captures`에 저장.
- **원격 조종**: 기존 `구글 계정 · 원격 제어`(Firebase 기기 페어링·인증) 화면을 엽니다. 뒤로가기는 들어온 화면(홈 또는 설정)으로 돌아갑니다.
- **얼굴 시선 추적**: 홈 캐릭터가 전면 카메라의 얼굴 위치를 따라 눈을 움직입니다. 프레임은 기기 안에서만 처리하며 저장·전송하지 않습니다.
- **홈 캐릭터**: 1.0.19의 눈 두 개만(감정 44종·모핑·깜빡임) 그립니다. 1.0.20의 다크 글래스 사각 셸(drawBody)은 뺐습니다.

## 구현 경계
- 카메라의 연속 인식은 기기 내 ML Kit 이미지 라벨링이며 Gemini Live 스트리밍이 아닙니다. "인식 결과 질문"은 인식된 라벨 텍스트를 NOX 에이전트에 보냅니다.
- 원격 조종은 기존 계정 페어링·인증·기기 승인 절차를 따릅니다. 제한 없는 원격 데스크톱이 아닙니다.
- WebView 실행은 사용자가 직접 만든 로컬 HTML/JS 아티팩트용입니다. 신뢰할 수 없는 원격 페이지를 로컬 아티팩트처럼 불러오지 마세요.

## 디자인
- Claude 다크 톤으로 통일: 1dp `NexusColors.Line` 보더, 16dp 라운드 카드(`ClaudeCard`), 공통 헤더(`ClaudePageHeader`), 버튼(`ClaudeButton`), 입력칸(`claudeFieldColors`), 색 토큰(`NexusColors`).
- 하위 화면 상단 뒤로가기 헤더는 어디서 왔는지(홈/설정)를 보여 주고 그 화면으로 돌아갑니다.

## 빌드
- `version.properties`: `versionCode=21` (`versionName 1.0.21`).
- 로컬 검증 (JDK 17 + Android SDK 36): `./gradlew --no-daemon --max-workers=1 -Dorg.gradle.jvmargs="-Xmx1200m -XX:MaxMetaspaceSize=420m -Dfile.encoding=UTF-8" -Dkotlin.compiler.execution.strategy=in-process testDebugUnitTest assembleRelease`.
- `app/google-services.json`은 기존 Firebase `remix-nexus-personal`(package `com.nexus.agent`) 그대로라 구글 로그인·원격 동기화가 유지됩니다.
