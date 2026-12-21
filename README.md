# NOX Web (v1.0.49)

NOX 앱을 웹으로 옮긴 개인 AI 비서 웹 앱입니다. GitHub Pages(`https://cmtp0531-wq.github.io/nexus/`)에서 바로 실행됩니다.

- 이 브랜치(`gh-pages`)는 빌드 결과물(`index.html`, `assets/`, `nox-logo.svg`)과 소스(`source/`)를 담고 있습니다.
- 소스 빌드: `cd source && npm install && npm run build` (Vite · React · TypeScript, `base: '/nexus/'`)
- 설정·API 키·대화 기록은 모두 브라우저의 `localStorage`에만 저장됩니다.

## 기능 (v1.0.49 — Android NOX 1.0.48~1.0.49 동기화)

- **✨ 프롬프트 보조 토글 + 목적별 프롬프트 차별화** — 설정 허브와 `+` 능력 시트에 `✨ 프롬프트 보조`(기본 켜짐). 화면 말풍선·기록에는 원문 그대로를 남기고, AI 에 보내는 요청만 목적별로 구조화·보강합니다.
  - 일반 대화: 1~3문장 즉답 · 자료조사·심층리서치: ① 핵심 요약 ② 배경·상세 분석(표/도표) ③ 장단점·리스크 ④ 출처·결론 4단 보고서 강제 · 코딩: 실행 가능한 완결형 HTML/CSS/JS 아티팩트 · 글쓰기: 도입–본론–결론 톤·구조 · 학습: 소크라테스식 단계별 질문
- **2단계 초고속 판별 → 전문 AI 협업 라우팅** — 0ms 규칙 판별로 일상 대화는 가장 빠른 모델(Cerebras·Groq·Flash-Lite…), 자료조사·코딩·글쓰기·학습은 분야별 전문 모델(Claude·GPT·Gemini Pro·DeepSeek…)로 자동 배정.
- **능력 중복 선택 + 리치 명령어** — `+` 시트에서 글쓰기·검색·심층리서치·깊게 생각하기·코딩·이미지 만들기·학습·프롬프트 보조를 여러 개 동시에 조합. `{boxstart}` 문서 박스 · `{quiz_mc}` `{quiz_sa}` 퀴즈 · `{chart}` 도표 · `{widget}` 인라인 시뮬레이션 · `{callout}` · `{steps}` · `{spoiler}`, 짧은 SVG/HTML 차트 코드는 말풍선 안에 바로 렌더링.
- **검색 · 심층리서치** — 위키백과 오픈 API로 자료를 모아 출처 번호·링크가 붙은 보고서를 쓰고, 웹 검색 출처 카드로 접어 볼 수 있음.
- **방 전환해도 백그라운드 작업 유지 + 다중 방 동시 진행** — 채팅방 A가 답변을 만드는 중에 방 B로 옮기거나 새 대화를 열어도 A 작업은 취소되지 않고 끝까지 완료되어 A 기록에 저장됩니다. 여러 방에서 동시에 답변을 생성할 수 있어요.
- **자동화 단톡방 UI/UX 통일** — 일반 채팅과 같은 말풍선·전송 시각·인용 답장·이모지 리액션(😂 👍 ❤️ 🔥 🥹 😮), 실행 중 다른 방 전환·동시 진행, 자유 자동화 커스텀 역할(이름·성향·전담 모델, 최대 8명), 실행 중 자유 개입(대기열 반영).
- **아티팩트 뷰어** — 미리보기 | 코드 · 다운로드 · 공유(Web Share/파일) · 보관함 저장 · AI 수정 입력 바 · 미리보기 JS 오류 배너(탭하면 AI가 즉시 수정).
- **음성·타이핑 동기화 + 이상한 태그 제거** — TTS 읽기 시 `[mood:…]`·`[react:…]`·`{boxstart}` 등 리치 태그·URL·표 구분선·LaTeX·장식 기호를 완전히 제거. 실제 재생이 시작된 순간부터 재생 위치에 맞춰 말풍선 타이핑이 흐르고, 타이핑 글자 수는 단조 증가합니다. 1,500자 이하 답변은 통째로 1회 읽기.
- 다크 / 클로드풍 라이트 모드 즉시 전환 · 푸시 분할 사이드바 · 시간대별 랜덤 인사말 104종 · Gem별 전용 모델 · 오프라인 안내
- AI 모델: Google Gemini, OpenRouter, NVIDIA NIM, Groq, Mistral, Cerebras, Z.ai, Cloudflare Workers AI, OpenAI, Anthropic Claude, DeepSeek, OpenAI 호환 직접 추가 · PC 로컬 AI(Ollama·LM Studio) · 브라우저 온디바이스 로컬 AI(WebLLM)

## 참고
- PC 로컬 AI(Ollama · LM Studio)는 PC 쪽에서 `OLLAMA_HOST=0.0.0.0`, `OLLAMA_ORIGINS=*`(또는 LM Studio 의 네트워크·CORS 허용)가 필요합니다. GitHub Pages 는 HTTPS라서 브라우저가 `http://192.168.x.x` 요청을 막으면 주소창 자물쇠 › 사이트 설정 › 안전하지 않은 콘텐츠 허용을 켜거나 HTTPS 터널(cloudflared 등) 주소를 사용하세요.
- 브라우저 온디바이스 로컬 AI(WebLLM)는 WebGPU를 지원하는 Chrome·Edge에서만 동작합니다.
