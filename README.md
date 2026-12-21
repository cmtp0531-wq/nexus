# NOX Web (v1.0.41)

NOX 앱을 웹으로 옮긴 개인 AI 비서 웹 앱입니다. GitHub Pages(`https://cmtp0531-wq.github.io/nexus/`)에서 바로 실행됩니다.

- 이 브랜치(`gh-pages`)는 빌드 결과물(`index.html`, `assets/`, `nox-logo.svg`)과 소스(`source/`)를 담고 있습니다.
- 소스 빌드: `cd source && npm install && npm run build` (Vite · React · TypeScript, `base: '/nexus/'`)
- 설정·API 키·대화 기록은 모두 브라우저의 `localStorage`에만 저장됩니다.

## 기능

- 다크 / 클로드풍 라이트 모드 즉시 전환 (사이드바 하단 · 설정)
- 푸시 분할 사이드바(모바일은 드로어) · 즉시 화면 전환 · 세션별 완전 격리
- 시간대별 랜덤 인사말 104종 + NOX 로고 등장 모션 · AI 응답 타이핑 모션
- 리치 출력: `{boxstart}` 문서 박스(복사·TXT 저장) · `{quiz_mc}` `{quiz_sa}` 퀴즈 · `{chart:bar|line|pie}` 도표 · `{callout}` · `{steps}` · `{spoiler}` · `{widget|sim}` 인라인 시뮬레이션 + [크게 보기]
- 클로드 스타일 전체화면 아티팩트 뷰어(미리보기 | 코드 · HTML/React 실행 · 다운로드 · 보관함)
- AI 모델: Google Gemini, OpenRouter, NVIDIA NIM, Groq, Mistral, Cerebras, Z.ai, Cloudflare Workers AI, OpenAI, Anthropic Claude, DeepSeek, OpenAI 호환 직접 추가
- PC 로컬 AI: Ollama(11434) · LM Studio(1234) 프리셋 + [연결 테스트 & 모델 불러오기] + [저장]
- 브라우저 온디바이스 로컬 AI: `@mlc-ai/web-llm` (WebGPU 지원 시, 미지원 브라우저는 안내)
- 자동화 협업실: 기획자·조사원·작성자·비평가 역할마다 다른 AI 모델 분산 배정 + 모델 배지
- 이미지 스튜디오: 나노바나나(Gemini) → Cloudflare FLUX → Pollinations 자동 폴백
- 음성: Web Speech 인식 · TTS(ElevenLabs / Fish Audio / 브라우저 기본 음성 남·여 피치)
- Gem별 전용 AI 모델 지정 · 오프라인 안내

## 참고
- PC 로컬 AI(Ollama · LM Studio)는 PC 쪽에서 `OLLAMA_HOST=0.0.0.0`, `OLLAMA_ORIGINS=*`(또는 LM Studio 의 네트워크·CORS 허용)가 필요합니다. GitHub Pages 는 HTTPS라서 브라우저가 `http://192.168.x.x` 요청을 막으면 주소창 자물쇠 › 사이트 설정 › 안전하지 않은 콘텐츠 허용을 켜거나 HTTPS 터널(cloudflared 등) 주소를 사용하세요.
- 브라우저 온디바이스 로컬 AI(WebLLM)는 WebGPU를 지원하는 Chrome·Edge에서만 동작합니다.
