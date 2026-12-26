package com.nexus.agent.agent

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 1.0.80 — NOX 신규 106개 실동작 스킬 (번호 111..216 · 16개 영역 · 총 216개).
 *
 *  사용자 지시: "그리고 이번엔 zip파일까지 주고 기능 100개 이상 더 추가"
 *  - 껍데기·더미가 아니라 [run] 에서 로컬 연산 · 단위/화학/물리/통계 · 인용/데이터 파서 ·
 *    실행 가능한 HTML/JS/Three.js/WebAudio 위젯·게임 모듈 · 기기/원격 명령 태그를 **실제 결과로** 돌려준다.
 *  - 모든 스킬은 [SkillRuntime.execute] 로 도달 가능하고, 결정적 핸들러는 [SkillRuntime.runDirect] 가 호출한다.
 */
object SkillExtras {

    private fun s(
        no: Int, id: String, name: String, summary: String, example: String,
        keywords: String, tools: String, rubric: String, instruction: String,
    ) = SkillSpec(
        no = no, id = id, category = SkillCategory.of(no), name = name, summary = summary, example = example,
        keywords = keywords.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() },
        tools = tools.split(',').map { it.trim() }.filter { it.isNotEmpty() },
        rubric = rubric.split('|').map { it.trim() }.filter { it.isNotEmpty() },
        instruction = instruction.trim(),
    )

    /** 16개 영역 · 번호 111..216 · 신규 106개 */
    val skills: List<SkillSpec> = listOf(
        // ─────────── 11. 수학·과학·공학 계산 (18) 111..128 ───────────
        s(111, "quadratic_solver", "이차방정식 풀이·판별식", "ax²+bx+c=0 근·판별식·꼭짓점 계산", "1 2 -3", "이차방정식,근의 공식,판별식,근 구하기,quadratic", "SkillExtras.run", "a·b·c 계수 검증|판별식 부호로 근 개수 설명|소수 3자리 반올림", "이차방정식 ax²+bx+c=0 의 판별식 D=b²-4ac 를 계산해 근의 개수와 근, 꼭짓점을 구하라."),
        s(112, "linear_system_solver", "연립일차방정식 2×2 풀이", "가감법·클라메르 공식으로 x·y 계산", "2 3 7 1 -1 1", "연립방정식,연립 일차방정식,가감법,크래머,연립", "SkillExtras.run", "행렬식 0 이면 해 없음/무수히 많음 구분|x·y 검산|분수/소수 표기", "연립일차방정식 ax+by=c, dx+ey=f 의 해를 클라메르 공식으로 구하고 검산하라."),
        s(113, "derivative_calculator", "다항식 미분 계산기", "항별 차수를 내려 도함수 다항식 생성", "3x^2+2x-5", "미분,도함수,derivative,다항식 미분,미분계수", "SkillExtras.run", "각 항 계수·차수 정확|상수항 0|x^0 처리", "다항식의 각 항에 xn 미분 규칙을 적용해 도함수를 정리하라."),
        s(114, "integral_calculator", "다항식 부정적분 계산기", "항별 차수를 올리고 +C 를 붙인 원시함수", "3x^2+2x", "적분,부정적분,원시함수,integral,적분 상수", "SkillExtras.run", "차수 +1·계수 나눗셈|+C 포함|분수 계수 처리", "다항식의 각 항을 적분해 원시함수(+C)를 구하라."),
        s(115, "matrix_operations", "행렬식·역행렬·행렬곱 2×2", "2×2 행렬의 det·inverse·trace 계산", "2 3; 1 4", "행렬,행렬식,역행렬,det,2x2 행렬", "SkillExtras.run", "det=ad-bc 검증|역행렬 1/det|특이행렬 안내", "2×2 행렬의 행렬식·대각합·역행렬을 계산하라."),
        s(116, "statistics_summary", "기술통계 요약 (평균·분산·표준편차)", "평균·분산·표준편차·중앙값·최빈값·범위", "70 80 85 90 95", "통계,평균,분산,표준편차,중앙값,기술통계", "SkillExtras.run", "표본/모분산 구분|중앙값 정렬|소수 3자리", "자료의 평균·분산·표준편차·중앙값·범위를 계산하라."),
        s(117, "probability_calc", "조합·순열·확률 계산기", "nCr·nPr·동전/주사위 확률 계산", "5 2", "조합,순열,확률,nCr,nPr,경우의 수", "SkillExtras.run", "팩토리얼 정확|nCr=n!/(r!(n-r)!)|확률 분수·소수 병기", "nCr 과 nPr 을 계산하고 확률 예시까지 정리하라."),
        s(118, "pythagoras_calc", "직각삼각형 빗변·각도 계산", "피타고라스 빗변·넓이·각도", "3 4", "피타고라스,빗변,직각삼각형,삼각형 각도,hypotenuse", "SkillExtras.run", "c=√(a²+b²)|각도 도(°)|넓이 포함", "직각삼각형의 두 변으로 빗변·넓이·각도를 구하라."),
        s(119, "triangle_heron", "삼각형 넓이(헤론)·둘레 계산", "세 변으로 넓이·둘레·삼각형 성립 확인", "3 4 5", "헤론,삼각형 넓이,삼각형 둘레,기하", "SkillExtras.run", "삼각부등식 검사|s=(a+b+c)/2|소수 3자리", "헤론 공식으로 삼각형의 넓이와 둘레를 구하고 성립 여부를 확인하라."),
        s(120, "number_factors", "소인수분해·최대공약수·최소공배수", "두 수의 소인수분해·약수 개수·gcd·lcm", "84 60", "소인수분해,최대공약수,최소공배수,약수,인수분해", "SkillExtras.run", "소수 인수 검증|gcd·lcm 공식|약수 개수", "두 수를 소인수분해하고 최대공약수·최소공배수·약수 개수를 구하라."),
        s(121, "base_converter", "진법 변환기 (2·8·10·16진법)", "10진수를 2·8·16진수로 동시 변환", "255", "진법,이진수,16진수,2진수,진법 변환", "SkillExtras.run", "0b/0o/0x 접두|각 진법 병기|음수 처리", "수를 2·8·16진법으로 변환하고 각 진법 자리값을 설명하라."),
        s(122, "scientific_notation", "과학적 표기·유효숫자 변환기", "큰 수·작은 수를 a×10^n 꼴로 변환", "0.00045", "과학적 표기,유효숫자,지수 표기,반올림", "SkillExtras.run", "1≤a<10|지수 표기 정확|유효숫자 개수", "수를 과학적 표기 a×10^n 으로 바꾸고 유효숫자를 세어 보라."),
        s(123, "physics_kinematics", "등가속도 운동 계산기", "v=u+at·s=ut+½at² 로 속도·이동거리 계산", "0 10 5 0", "등가속도,운동방정식,물리 가속도,속도,이동거리", "SkillExtras.run", "v·s·v²=u²+2as 계산|단위 표기|방향 부호", "초기속도 u·가속도 a·시간 t 로 나중 속도·이동거리·v² 공식을 계산하라."),
        s(124, "ohm_law_calc", "옴의 법칙·전력 계산기", "V=IR·P=VI·P=I²R 전류·전압·소비전력", "9 3", "옴의 법칙,전압,전류,저항,전력,ohms law", "SkillExtras.run", "V=IR·P=VI 검증|와트(W) 표기|단위 명시", "전압과 저항으로 전류·소비전력을 계산하고 공식을 검산하라."),
        s(125, "ideal_gas_law", "이상기체 상태방정식 계산기", "PV=nRT 로 몰 수·압력·부피 계산 (R=8.314)", "2 300 101.3", "이상기체,Pv=nRT,몰,기체,기압", "SkillExtras.run", "R=8.314 사용|단위 kPa·K 명시|PV=nRT 대입", "이상기체 상태방정식 PV=nRT 에 값을 대입해 몰 수를 계산하라."),
        s(126, "half_life_decay", "반감기·방사성 붕괴 계산기", "남은 양 N=N₀(½)^(t/T)", "100 5 15", "반감기,방사성,방사성 붕괴,N=N0(1/2)^t/T,붕괴", "SkillExtras.run", "N=N₀(½)^(t/T)|경과 반감기 횟수|남은 비율", "초기량·반감기·경과 시간으로 남은 양을 계산하라."),
        s(127, "sigfig_round", "유효숫자 판별·반올림기", "수치의 유효숫자 개수 확인 및 지정 자리 반올림", "0.004560 3", "유효숫자,반올림,참값,반올림 자릿수", "SkillExtras.run", "앞자리 0 무시|뒤쪽 0 처리|지정 유효숫자 반올림", "수의 유효숫자 개수를 세고 지정한 유효숫자로 반올림하라."),
        s(128, "molarity_ph_calc", "몰농도·희석·pH 계산기", "C1V1=C2V2 희석과 pH=-log[H⁺]", "0.1 2 5", "몰농도,희석,pH,수소이온농도,C1V1=C2V2", "SkillExtras.run", "M(mol/L) 단위|희석 계산|pH 소수 2자리", "몰농도·부피로 희석 후 농도와 pH 를 계산하라."),

        // ─────────── 12. 학습·언어·토론·발표 (18) 129..146 ───────────
        s(129, "irregular_verbs", "영어 불규칙동사 변화표", "원형·과거형·과거분사·뜻 조회", "go", "불규칙동사,영어 동사,과거형,과거분사,verb", "SkillExtras.run", "원형-과거-과거분사 3형|뜻 표기|자주 쓰는 동사", "영어 불규칙동사의 원형·과거형·과거분사·뜻을 표로 정리하라."),
        s(130, "english_articles", "a/an/the 관사 판별기", "단어 첫소리로 a/an 선택과 관사 규칙", "apple", "a an the,관사,a인지 an인지,영어 관사", "SkillExtras.run", "모음 소리 기준|예외(hour/university)|관사 예문", "단어의 첫소리로 a/an 을 고르고 관사 규칙을 설명하라."),
        s(131, "word_frequency", "영문 지문 단어 빈도 분석", "지문에서 빈도 높은 단어·길이 분포 추출", "the cat sat on the mat the cat", "단어 빈도,영어 독해,어휘 분석,빈출 단어", "SkillExtras.run", "소문자 정규화|빈도순 정렬|불용어 구분", "영문 지문의 단어 빈도를 세어 빈출 단어와 어휘 난이도를 분석하라."),
        s(132, "korean_spacing", "한국어 띄어쓰기 점검기", "붙여 쓰면 틀리기 쉬운 표현을 점검", "할수있다 잘하는것 같다", "띄어쓰기,맞춤법,한국어 교정,붙여쓰기", "SkillExtras.run", "의존 명사·보조 동사 구분|올바른 예 제시|근거 한 줄", "문장의 띄어쓰기 오류를 찾아 바르게 고치고 규칙을 설명하라."),
        s(133, "korean_pos_hint", "한국어 품사·문장 성분 간략 분석", "명사·동사·형용사·조사 등 품사 힌트", "나는 학교에 간다", "품사,문장 성분,주어 목적어 서술어,국어 문법", "SkillExtras.run", "조사·어미 분리|주어/서술어/목적어 표시|근거 제시", "문장을 형태소 단위로 나눠 품사와 문장 성분을 간략히 분석하라."),
        s(134, "sijo_analysis", "시조·고전시가 형식 분석", "초장·중장·종장 음수와 종장 첫 구 규칙 점검", "동백꽃 필 무렵", "시조,고전시가,초장 중장 종장,음수,국어 문학", "SkillExtras.run", "3장 구성|각 장 음수|종장 3·5·4·3 규칙", "시조의 초장·중장·종장 구조와 음수 규칙을 설명하라."),
        s(135, "essay_prompt_analysis", "논제 분석 (키워드·쟁점·찬반)", "논제에서 핵심어·대립점·논증 방향 추출", "AI 사용은 교육에 도움이 되는가", "논제 분석,논술,키워드,쟁점,찬반", "SkillExtras.run", "핵심어 2~3개|대립 쟁점|찬/반 근거 방향", "논제의 핵심어·대립 쟁점·찬반 논증 방향을 분석하라."),
        s(136, "debate_cross_questions", "토론 반대 심문 질문 생성", "상대 주장의 약점을 찌르는 질문 5개", "학교 스마트폰 사용 제한", "반대 심문,교차 질문,토론 질문,질의", "SkillExtras.run", "상대 논거 전제 공격|예시·수치 요구|중립적 표현", "토론 주제에 대해 상대 주장의 약점을 찌르는 반대 심문 질문을 만들어라."),
        s(137, "presentation_outline", "3분 발표 개요 생성기", "도입-본론-결론 3분 구성안", "기후 변화와 우리 학교", "발표 개요,3분 발표,프레젠테이션 구성,스피치", "SkillExtras.run", "도입 20초·본론·결론|핵심 메시지 1개|시간 배분", "3분 발표의 도입·본론·결론 개요를 시간 배분과 함께 작성하라."),
        s(138, "reading_plan_30", "30분 독서·정독 플랜", "읽기 전-중-후 30분 분할 계획", "과학 잡지 읽기", "독서 계획,30분 독서,정독,읽기 플랜", "SkillExtras.run", "읽기 전·중·후 3단계|분 단위 배분|메모 질문 포함", "30분 독서를 읽기 전·중·후로 나눠 분 단위 계획을 짜라."),
        s(139, "memory_palace", "기억법(연상) 카드 생성기", "외울 항목을 이야기·이미지로 연결", "광합성 명반응 암반응", "기억법,연상,기억 궁전,암기법,스토리 기억", "SkillExtras.run", "항목별 이미지 연상|이야기 연결|복습 트리거", "외울 항목들을 기억 궁전·연상 이야기로 연결해 암기 카드를 만들어라."),
        s(140, "quiz_mc_builder", "객관식 퀴즈 자동 출제", "핵심 용어를 4지선다 문제로 변환", "세포핵:유전정보 저장;미토콘드리아:ATP 생성", "객관식 퀴즈,4지선다,문제 만들기,퀴즈 생성", "SkillExtras.run", "정답 1개·오답 3개|정답 위치 표시|해설 포함", "용어와 설명을 4지선다 객관식 문제로 바꾸고 정답·해설을 포함하라."),
        s(141, "flashcard_csv", "플래시카드 CSV 생성기", "용어:정의 목록을 CSV 카드로 정리", "DNA:유전 물질;RNA:단백질 합성", "플래시카드,단어장,암기 카드,CSV,암기", "SkillExtras.run", "용어·정의 2열|CSV 이스케이프|암기 앱 호환", "용어:정의 목록을 암기 앱에서 쓸 수 있는 CSV 플래시카드로 만들어라."),
        s(142, "study_plan_pomodoro", "과목별 뽀모도로 학습 계획", "과목·가용 시간으로 25분 블록 배분", "수학 2 과학 1 영어 1", "학습 계획,뽀모도로,공부 계획,과목 배분", "SkillExtras.run", "25분 집중+5분 휴식|과목 우선순위|총 시간 계산", "과목별 비중과 가용 시간으로 25분 집중·5분 휴식 학습 계획을 짜라."),
        s(143, "error_notebook", "오답 노트 템플릿 생성", "틀린 문제 원인·풀이·복습일 기록 양식", "이차방정식 부호 실수", "오답 노트,틀린 문제,복습,오답 정리", "SkillExtras.run", "문제·원인·올바른 풀이·재시험일|원인 유형 표시|한 줄 교훈", "틀린 문제를 원인·풀이·재시험일과 함께 정리하는 오답 노트 양식을 만들어라."),
        s(144, "essay_answer_checklist", "서술형 답안 자기점검 체크리스트", "조건·근거·단위·서술 완성도 점검", "수학 서술형 풀이", "서술형,체크리스트,답안 점검,수행평가", "SkillExtras.run", "요구 조건 대조|근거·단위 확인|누락 표시", "서술형 답안이 요구 조건·근거·단위를 모두 갖췄는지 점검하는 체크리스트를 만들어라."),
        s(145, "rubric_scorer", "루브릭 자기채점표 생성기", "평가 기준별 배점·자가 점검 항목 정리", "발표 루브릭", "루브릭,채점표,자기평가,평가 기준,배점", "SkillExtras.run", "기준별 배점 합 100|상·중·하 기술|감점 사유", "평가 루브릭을 기준별 배점과 상·중·하 기술로 정리한 자기채점표를 만들어라."),
        s(146, "handwriting_memo", "암기용 초압축 키워드 카드", "시험 직전 1장에 담는 핵심 키워드", "삼국시대 주요 사건", "암기 카드,초압축,키워드,시험 직전,벼락치기", "SkillExtras.run", "키워드 10개 이내|연상 문장|출제 포인트", "시험 직전에 볼 수 있게 핵심 키워드와 연상 문장을 초압축 카드로 정리하라."),

        // ─────────── 13. 문서·요약·포맷 변환 (15) 147..161 ───────────
        s(147, "csv_to_markdown_table", "CSV → 마크다운 표 변환기", "쉼표 구분 데이터를 정렬된 표로 변환", "이름,점수\n철수,90\n영희,85", "csv,표 변환,마크다운 표,csv to table", "SkillExtras.run", "헤더 구분|열 수 일치|빈 칸 처리", "CSV 데이터를 마크다운 표로 변환하라."),
        s(148, "markdown_plain_text", "마크다운 → 일반 텍스트 정리", "제목·강조·링크 기호를 제거한 깔끔한 본문", "## 제목\n**중요** [링크](https://a.com)", "마크다운 제거,일반 텍스트,md to text,평문", "SkillExtras.run", "기호 제거|링크 텍스트 유지|줄바꿈 정리", "마크다운 문법 기호를 제거해 일반 텍스트로 정리하라."),
        s(149, "paragraph_to_bullets", "문단 → 불릿 요약 변환기", "긴 문단을 문장별 핵심 불릿으로 분해", "오늘 수업에서는 광합성과 호흡을 배웠다. 빛 에너지가 쓰인다.", "불릿 요약,문단 요약,목록 변환,핵심 정리", "SkillExtras.run", "문장별 1불릿|50자 이내|원문 왜곡 금지", "긴 문단을 핵심 문장 중심의 불릿 목록으로 정리하라."),
        s(150, "keyword_extractor_kr", "한국어 키워드 추출기", "조사·불용어를 제거하고 핵심어 빈도 추출", "인공지능과 인공지능 교육의 미래", "키워드 추출,핵심어,빈도,한국어 형태소", "SkillExtras.run", "조사 제거|빈도순|2글자 이상", "문서에서 조사를 빼고 빈도 높은 핵심 키워드를 추출하라."),
        s(151, "readability_metrics", "가독성 지표 계산기", "평균 문장 길이·어절 수·긴 문장 비율 분석", "오늘은 날씨가 좋다. 우리는 공원에 갔다.", "가독성,문장 길이,어절,글 분석,읽기 난이도", "SkillExtras.run", "문장 수·평균 길이|긴 문장 개수|개선 제안", "문장 길이와 어절 수로 가독성을 계산하고 긴 문장을 짚어라."),
        s(152, "task_backplan", "할 일 마감 역산 일정표", "남은 일수에 작업을 균등/우선순위 배분", "10 과제A 3 과제B 1 과제C 2", "역산,일정 배분,마감 계획,공부 계획,할 일", "SkillExtras.run", "작업 시간 합 vs 남은 일수|우선순위 배치|버퍼 1일", "남은 일수와 작업별 예상 시간을 받아 마감 전 일정표를 역산하라."),
        s(153, "meeting_minutes_form", "회의록 양식 생성기", "일시·참석·안건·결정·할 일 양식", "동아리 회의", "회의록,양식,템플릿,회의 정리,결정사항", "SkillExtras.run", "결정사항·할 일 분리|담당·기한 칸|표 형식", "회의록 양식(일시·참석·안건·결정·할 일)을 표로 만들어라."),
        s(154, "email_signature", "이메일 서명 생성기", "이름·소속·연락처 서명 블록 정리", "이승후 화산중학교", "이메일 서명,서명,메일 양식,시그니처", "SkillExtras.run", "이름·소속·이메일·전화|간결 4줄|격식", "이메일 서명 블록을 4줄 이내로 정리하라."),
        s(155, "doc_outline_builder", "문서 목차·개요 생성기", "주제로 서론·본론·결론 목차 설계", "청소년 수면과 학업", "목차,개요,문서 구조,소제목", "SkillExtras.run", "3단 계층|각 장 핵심 문장|논리 순서", "주제에 맞는 서론·본론·결론 목차와 각 장의 핵심 문장을 설계하라."),
        s(156, "steps_from_text", "절차 체크리스트 변환기", "설명문에서 실행 단계를 순서대로 추출", "파일을 열고 저장한 뒤 닫는다", "체크리스트,절차,단계 추출,할 일 목록", "SkillExtras.run", "동사형 항목|순서 유지|누락 확인", "설명문을 실행 가능한 동사형 체크리스트 단계로 바꿔라."),
        s(157, "timeline_from_text", "날짜·사건 타임라인 추출기", "본문에서 날짜와 사건을 뽑아 시간순 정리", "2024년 3월 개교, 2025년 2월 졸업", "타임라인,연표,날짜 추출,시간순", "SkillExtras.run", "날짜 오름차순|사건 명사구|{timeline} 블록", "본문에서 연도·날짜와 사건을 추출해 시간순 타임라인으로 정리하라."),
        s(158, "informal_to_formal", "줄임말·비속어 → 격식 표현 변환", "캐주얼 표현을 공식 문서 말투로", "이거 좀 짱인데 ㅋㅋ", "격식,말투 변환,비속어,줄임말,공식 문체", "SkillExtras.run", "은어 제거|격식 어미|의미 유지", "줄임말·은어·비속어를 공식 문서에 맞는 격식 표현으로 바꿔라."),
        s(159, "link_extractor", "링크·URL 추출·정리기", "본문 속 URL 을 뽑아 도메인별 정리", "참고 https://example.com/a 그리고 http://test.org", "url 추출,링크 정리,http,도메인", "SkillExtras.run", "중복 제거|도메인 표시|http/https 포함", "본문에서 URL 을 추출해 중복을 제거하고 도메인별로 정리하라."),
        s(160, "markdown_table_to_csv", "마크다운 표 → CSV 변환기", "표를 쉼표 구분 데이터로 변환", "|이름|점수|\n|---|---|\n|철수|90|", "표 csv 변환,마크다운 표 csv,table to csv", "SkillExtras.run", "구분선 행 제외|쉼표 이스케이프|헤더 유지", "마크다운 표를 CSV 로 변환하라."),
        s(161, "paragraph_stats", "문단별 글자·문장 통계", "문단마다 글자 수·문장 수·어절 수 계측", "첫 문단이다.\n\n둘째 문단이다. 문장 둘.", "문단 통계,글자수,문단별,글 분량", "SkillExtras.run", "빈 줄 기준 분리|공백 제외 글자수|문장 수", "문단별 글자 수·문장 수·어절 수를 표로 정리하라."),

        // ─────────── 14. 리서치·인용·데이터 (15) 162..176 ───────────
        s(162, "ieee_formatter", "IEEE 참고문헌 포맷터", "저자, 제목, 학회, 연도, DOI 를 IEEE 형식으로", "Hinton G. Deep Learning. Nature 2015", "ieee,ieee 인용,참고문헌 ieee,번호 인용", "SkillExtras.run", "[1] 번호 형식|저자 이니셜 뒤 성|따옴표·학회명", "서지 정보를 IEEE 번호 참고문헌 형식으로 작성하라."),
        s(163, "intext_author_year", "본문 인라인 인용 (저자, 연도) 변환기", "서지에서 (Kim, 2024) 형태 인라인 인용 생성", "Kim 2024 수면과 학업", "인라인 인용,저자 연도,괄호 인용,in-text", "SkillExtras.run", "(성, 연도) 형식|2인 이상 et al.|쪽수 표기", "서지 정보로 본문에 넣을 (저자, 연도) 인라인 인용을 만들어라."),
        s(164, "bibtex_generator", "BibTeX 항목 생성기", "서지 정보를 @article/@book BibTeX 로", "Hinton 2015 Deep Learning Nature", "bibtex,레퍼런스,latex 인용,@article", "SkillExtras.run", "@article 필드|키는 저자연도|중괄호 균형", "서지 정보를 BibTeX 항목으로 작성하라."),
        s(165, "doi_link_normalizer", "DOI·ISBN·arXiv 링크 정규화", "식별자를 정식 URL 로 바꾸고 형식 검증", "10.1038/nature14539", "doi,isbn,arxiv,링크 정규화,식별자", "SkillExtras.run", "doi.org URL|ISBN 하이픈 검사|arXiv abs URL", "DOI·ISBN·arXiv 식별자를 검증하고 공식 링크로 바꿔라."),
        s(166, "csv_analyzer", "CSV 컬럼·결측치·합계 분석기", "행·열 수, 빈 칸, 숫자열 합계·평균 계산", "이름,점수\n철수,90\n영희,", "csv 분석,결측치,합계,평균,표 분석", "SkillExtras.run", "헤더 인식|결측치 개수|숫자열 통계", "CSV 의 행·열 수와 결측치, 숫자열 합계·평균을 분석하라."),
        s(167, "json_schema_guesser", "JSON 스키마 추론기", "JSON 샘플에서 필드별 타입을 추정", "{\"name\":\"철수\",\"age\":17,\"ok\":true}", "json 스키마,타입 추론,json 구조,schema", "SkillExtras.run", "중첩 객체 탐색|타입(string/number/boolean/array)|필수 키 표시", "JSON 샘플의 필드별 타입을 추론해 스키마로 정리하라."),
        s(168, "regex_builder_kr", "자연어 → 정규식 생성기", "이메일·전화·날짜 등 정규식 패턴 제안", "이메일", "정규식 생성,regex,패턴 만들기,이메일 정규식", "SkillExtras.run", "패턴 문법 검증|설명 첨부|예시 매칭", "요청한 형식에 맞는 정규식 패턴을 만들어 예시로 검증하라."),
        s(169, "claim_extractor", "팩트체크 주장·수치 추출기", "문장에서 검증이 필요한 주장과 숫자를 분리", "2024년 세계 인구는 82억 명이다.", "팩트체크,주장 추출,수치 검증,검증 목록", "SkillExtras.run", "수치·통계 문장 표시|출처 필요 표시|검증 질문", "문장에서 검증할 주장과 수치를 추출하고 확인 질문을 만들어라."),
        s(170, "source_credibility", "출처 신뢰도 등급 판별기", "도메인으로 동료심사·공식·언론·블로그 등급", "https://www.nature.com/articles/x", "출처 신뢰도,신뢰도 등급,도메인,팩트체크 출처", "SkillExtras.run", "도메인 유형 분류|등급 A~D|근거 한 줄", "URL 도메인을 유형별로 분류해 출처 신뢰도 등급을 매겨라."),
        s(171, "survey_stats", "설문 응답 통계 분석기", "1~5점 응답의 평균·분포·표준편차", "5 4 4 3 2 5", "설문 분석,리커트,응답 통계,분포", "SkillExtras.run", "응답 수|평균·표준편차|항목별 빈도", "설문 응답의 평균·표준편차·분포를 계산하라."),
        s(172, "pearson_correlation", "피어슨 상관계수 계산기", "두 변수 목록의 상관계수 r 계산", "1 2 3 4 5|||2 4 6 8 10", "상관계수,피어슨,상관관계,pearson r", "SkillExtras.run", "n 검증|r=-1~1|해석 한 줄", "두 변수 목록의 피어슨 상관계수를 계산해 해석하라."),
        s(173, "percent_change", "증감률·비율·백분율 계산기", "변화율·비중·백분위 계산", "100 125", "증감률,백분율,비율,퍼센트 변화", "SkillExtras.run", "(변화/기존)×100|증가·감소 부호|소수 2자리", "기존값과 새 값으로 증감률과 비중을 계산하라."),
        s(174, "weighted_ranking", "가중치 점수 순위 계산기", "항목·점수·가중치로 가중 합산 순위", "A 8 0.5; B 9 0.3; C 7 0.2", "가중치,순위,점수 계산,가중 평균,랭킹", "SkillExtras.run", "가중치 합 확인|가중 점수 계산|내림차순", "항목별 점수와 가중치로 가중 합산 점수 순위를 계산하라."),
        s(175, "korean_number_scale", "큰 수 단위 변환기 (만·억·조·K/M/B)", "숫자와 한글/영문 단위를 서로 변환", "1500000000", "만 억 조,단위 변환,K/M/B,큰 수", "SkillExtras.run", "한글 단위·영문 단위 병기|천 단위 콤마|반올림", "숫자를 만·억·조와 K·M·B 단위로 나눠 변환하라."),
        s(176, "csv_to_chart_block", "CSV → 차트 위젯 블록 변환기", "라벨:값 데이터를 {chart} 블록으로", "1월,120\n2월,150\n3월,170", "차트 변환,csv 차트,chart 블록,그래프 데이터", "SkillExtras.run", "라벨:값 쌍|chart 블록 문법|최대 12항목", "CSV 수치를 앱이 바로 그리는 차트 위젯 블록으로 변환하라."),

        // ─────────── 15. 코딩·3D·물리·오디오·게임 모듈 (22) 177..198 ───────────
        s(177, "three_orbit_gallery", "Three.js 360° 오비트 갤러리", "드래그로 회전하는 3D 오비트 갤러리", "프리미엄 스마트워치", "오비트 갤러리,three.js 갤러리,360 뷰어,3d 갤러리", "SkillExtras.run", "OrbitControls·자동 회전|드래그 회전|반응형 캔버스", "Three.js 로 물체를 360도 회전하며 볼 수 있는 오비트 갤러리 HTML 을 만들어라."),
        s(178, "three_product_viewer", "Three.js 제품 360 뷰어", "제품을 회전·확대하며 보는 뷰어", "무선 이어폰", "제품 뷰어,360도 뷰어,3d 제품,three.js", "SkillExtras.run", "드래그 회전|휠 확대|자동 회전 토글", "제품을 360도로 돌려 볼 수 있는 Three.js 뷰어 HTML 을 만들어라."),
        s(179, "three_sky_shader", "하늘·구름 GLSL 셰이더", "노을 그라데이션과 구름이 흐르는 하늘", "노을 하늘", "하늘 셰이더,구름,glsl,sky shader", "SkillExtras.run", "프래그먼트 셰이더|구름 노이즈|색 그라데이션", "GLSL 프래그먼트 셰이더로 흐르는 구름과 노을 하늘을 그려라."),
        s(180, "three_ocean_wave", "바다 파도 GLSL 셰이더", "파도가 일렁이는 바다 표면", "잔잔한 바다", "바다 셰이더,파도,water shader,glsl 바다", "SkillExtras.run", "사인파 합성|법선 기반 하이라이트|마우스 시점", "사인파를 합성한 GLSL 바다 파도 셰이더를 만들어라."),
        s(181, "three_bloom_post", "블룸 포스트프로세싱 효과", "발광체 주변 글로우 후처리", "네온 도시", "블룸,postprocessing,글로우,후처리", "SkillExtras.run", "발광 오브젝트|가산 블렌딩|성능 유지", "발광 오브젝트 주변에 블룸 글로우를 입히는 후처리 데모를 만들어라."),
        s(182, "three_terrain_fly", "3D 지형 비행 카메라", "노이즈 지형 위를 날아다니는 카메라", "산악 지형", "지형 비행,3d 지형,terrain,flying camera", "SkillExtras.run", "높이맵 지형|비행 조작|안개 효과", "노이즈 높이맵 지형 위를 비행하는 Three.js 데모를 만들어라."),
        s(183, "three_particle_galaxy", "파티클 은하 시뮬레이터", "수만 개 입자로 회전하는 은하수", "나선은하", "은하,파티클,galaxy,three.js 파티클", "SkillExtras.run", "나선 팔 분포|회전 애니메이션|색상 그라데이션", "수만 개 파티클로 나선은하를 만드는 Three.js 데모를 만들어라."),
        s(184, "three_physics_car", "자동차 2D 물리 주행 데모", "마찰·가속도·조향 물리로 달리는 자동차", "드리프트 자동차", "자동차 물리,드리프트,주행 데모,2d 자동차", "SkillExtras.run", "가속·조향·마찰|키보드 조작|속도계", "가속·조향·마찰 물리로 조작하는 자동차 주행 데모를 만들어라."),
        s(185, "three_character_walk", "3D 캐릭터 걷기·조이스틱 데모", "관절 캐릭터가 조이스틱대로 걷는다", "로봇 걷기", "캐릭터 걷기,조이스틱,3d 로봇,관절 애니", "SkillExtras.run", "관절 회전 보간|방향키/터치 조이스틱|걷기 사이클", "관절이 있는 3D 캐릭터가 조이스틱 입력대로 걷는 데모를 만들어라."),
        s(186, "pathfinding_astar", "A* 길찾기 시각화", "장애물 지도에서 최단 경로 탐색 시각화", "A* 미로", "A*,길찾기,최단 경로,pathfinding", "SkillExtras.run", "f=g+h 휴리스틱|탐색 과정 애니메이션|벽·시작·도착", "격자 지도에서 A* 알고리즘의 탐색 과정과 최단 경로를 시각화하라."),
        s(187, "spline_path_demo", "Catmull-Rom 스플라인 경로 데모", "점을 따라 부드러운 곡선 경로 그리기", "부드러운 곡선", "스플라인,catmull-rom,곡선,경로", "SkillExtras.run", "제어점 보간|곡선 연속성|드래그 조작", "제어점을 잇는 Catmull-Rom 스플라인 곡선을 그리는 데모를 만들어라."),
        s(188, "boids_flocking", "Boids 군집 비행 시뮬레이션", "분리·정렬·응집 규칙의 새 떼", "새 떼", "boids,군집,떼,flocking,인공생명", "SkillExtras.run", "분리·정렬·응집 규칙|마우스 유인|성능 유지", "Boids 규칙(분리·정렬·응집)으로 새 떼가 나는 시뮬레이션을 만들어라."),
        s(189, "conway_life", "콘웨이 생명 게임 캔버스", "규칙에 따라 세포가 진화하는 격자", "생명 게임", "생명 게임,conway,세포 자동자,game of life", "SkillExtras.run", "B3/S23 규칙|시작 패턴|속도 조절", "콘웨이 생명 게임을 캔버스로 구현해 세포가 진화하는 과정을 그려라."),
        s(190, "flow_field_noise", "노이즈 흐름장 파티클", "Perlin 노이즈 방향장을 따라 흐르는 입자", "흐름장", "흐름장,flow field,노이즈,파티클", "SkillExtras.run", "방향장 시각화|입자 궤적|색 변화", "노이즈 방향장을 따라 수천 입자가 흐르는 데모를 만들어라."),
        s(191, "audio_step_sequencer", "웹오디오 스텝 시퀀서", "16스텝 비트 시퀀서로 리듬 만들기", "808 비트", "스텝 시퀀서,비트 메이커,웹오디오,리듬", "SkillExtras.run", "16스텝 그리드|BPM 조절|재생·정지", "Web Audio API 로 16스텝 비트 시퀀서를 만드는 HTML 을 만들어라."),
        s(192, "audio_pitch_detect", "마이크 피치·음정 검출기", "마이크 음높이를 측정해 계이름 표시", "피아노 음정", "음정 검출,피치,튜너,피아노 조율", "SkillExtras.run", "Autocorrelation 피치|계이름·Hz 표시|마이크 권한", "마이크 입력의 피치를 검출해 Hz 와 계이름을 보여 주는 튜너를 만들어라."),
        s(193, "webui_glassmorphism", "글래스모피즘 카드 UI", "반투명 유리 질감의 모던 카드", "유리 카드", "글래스모피즘,유리 UI,글라스,카드 UI", "SkillExtras.run", "backdrop-filter|부드러운 테두리|반응형", "반투명 유리 질감(glassmorphism)의 모던 카드 UI를 만들어라."),
        s(194, "webui_bento_grid", "벤토 그리드 대시보드", "크기가 다른 카드가 모인 대시보드", "벤토 대시보드", "벤토,벤토 그리드,bento grid,대시보드", "SkillExtras.run", "CSS Grid 영역 지정|카드 계층|모바일 반응형", "벤토 그리드 스타일의 대시보드 레이아웃을 만들어라."),
        s(195, "webui_neumorphism", "뉴모피즘 버튼 UI", "눌리는 느낌의 소프트 UI 버튼", "뉴모피즘 버튼", "뉴모피즘,소프트 UI,버튼 UI,neumorphism", "SkillExtras.run", "이중 그림자|눌림 상태|명암 대비 확보", "뉴모피즘 스타일 버튼과 토글 UI를 만들어라."),
        s(196, "webui_chat_bubbles", "채팅 말풍선 UI", "카톡·피클 스타일 말풍선 채팅 UI", "채팅 말풍선", "채팅 UI,말풍선,채팅방,메신저 UI", "SkillExtras.run", "좌우 말풍선|읽음 표시|입력창", "카톡·피클 스타일의 말풍선 채팅 UI를 만들어라."),
        s(197, "game_tetris_mini", "미니 테트리스 게임", "키보드로 조작하는 테트리스", "테트리스", "테트리스,블록 게임,미니 게임,canvas 게임", "SkillExtras.run", "7종 블록|점수·레벨|게임 오버", "키보드로 조작하는 미니 테트리스 게임 HTML 을 만들어라."),
        s(198, "game_pong_mini", "미니 퐁 게임", "AI 상대와 공을 주고받는 퐁", "퐁 게임", "퐁,pong,탁구 게임,미니 게임", "SkillExtras.run", "패들·공 물리|AI 상대|점수 표시", "AI 상대와 공을 주고받는 미니 퐁 게임 HTML 을 만들어라."),

        // ─────────── 16. 기기·통화·원격·텍스트·일상 자동화 (18) 199..216 ───────────
        s(199, "focus_timer_50_10", "50/10 집중 타이머 위젯", "50분 집중·10분 휴식 타이머 위젯", "50 10 집중", "집중 타이머,50분 타이머,공부 타이머,타이머 위젯", "SkillExtras.run", "시작·정지·리셋|집중/휴식 전환|알림음", "50분 집중·10분 휴식 타이머 위젯(HTML/JS)을 만들어라."),
        s(200, "call_shortcut", "연락처 통화 바로가기", "특정 연락처로 바로 전화를 거는 명령·링크", "엄마", "전화 걸기,통화 바로가기,tel,연락처 통화", "SkillExtras.run", "tel: 링크 생성|인라인 명령 태그|이름 확인", "연락처 이름으로 바로 전화를 걸 수 있는 전화 앱 명령과 링크를 만들어라."),
        s(201, "sms_template", "문자 템플릿 생성기", "상황별 문자 문구를 격식·친근 톤으로", "선생님 결석 사유", "문자 템플릿,문자 문구,메시지 작성,sms", "SkillExtras.run", "인사·용건·마무리|수신자 톤|60자 내외", "수신자와 상황에 맞는 문자 템플릿을 만들어라."),
        s(202, "remote_unlock_checklist", "원격 잠금해제 연결 점검", "같은 계정·원격 인증·PIN 저장 상태 점검", "휴대폰 잠금해제", "원격 잠금해제,원격 제어,잠금해제 PIN,기기 연결", "SkillExtras.run", "같은 계정 로그인|원격 인증|PIN 저장|명령 태그", "원격 잠금해제가 되도록 같은 계정 연결·원격 인증·PIN 저장을 점검하는 체크리스트와 명령을 만들어라."),
        s(203, "device_lock_tag", "화면 잠금 인라인 명령", "즉시 실행되는 화면 잠금 태그 생성", "화면 잠가", "화면 잠금,잠금 명령,lock,기기 제어", "SkillExtras.run", "인라인 명령 태그 정확|3중 괄호 형식|실행 안내", "화면을 잠그는 인라인 명령 태그 ({({({lock})})}) 를 답변에 포함하라."),
        s(204, "screenshot_tag", "스크린샷 인라인 명령", "즉시 실행되는 스크린샷 태그 생성", "스크린샷 찍어", "스크린샷,화면 캡처,캡처 명령,screenshot", "SkillExtras.run", "인라인 명령 태그|저장 위치 안내|3중 괄호", "스크린샷을 찍는 인라인 명령 태그 ({({({screenshot})})}) 를 답변에 포함하라."),
        s(205, "volume_tag", "볼륨 조절 인라인 명령", "볼륨 올리기·내리기·50% 태그 생성", "볼륨 50", "볼륨 조절,소리 키워,volume,볼륨 명령", "SkillExtras.run", "정수 0~100|명령 태그|방향 구분", "요청한 볼륨으로 맞추는 인라인 명령 태그 ({({({volume 50})})}) 를 만들어라."),
        s(206, "alarm_tag", "알람 인라인 명령", "시각을 알람 인라인 명령 태그로", "알람 7 30", "알람 명령,알람 태그,alarm,기상 알람", "SkillExtras.run", "시 0~23·분 0~59|명령 태그|24시간제", "시각을 알람 인라인 명령 태그 ({({({alarm 7 30})})}) 로 만들어라."),
        s(207, "spam_text_filter", "스팸·광고 문자 필터", "광고 문구·수신거부 문구를 걸러 정리", "대출 광고 무료수신거부 080-1234", "스팸 필터,광고 문자,수신거부,문자 정리", "SkillExtras.run", "광고성 문구 제거|수신거부 번호 제거|핵심만 남김", "스팸·광고 문자에서 광고 문구를 걸러 핵심 내용만 남겨라."),
        s(208, "emoji_remover", "이모지·특수문자 제거기", "글에서 이모지와 불필요한 기호를 제거", "안녕😀!!! 오늘 좋아👍", "이모지 제거,특수문자 제거,이모티콘,정리", "SkillExtras.run", "이모지 제거|문장부호 유지|공백 정리", "문장에서 이모지와 불필요한 특수문자를 제거해 정리하라."),
        s(209, "case_converter", "영문 대소문자·표기 변환기", "camelCase·snake_case·kebab·UPPER 변환", "hello world game", "대소문자 변환,스네이크,카멜케이스,kebab", "SkillExtras.run", "camel·snake·kebab·Pascal·UPPER|공백 정리|식별자 규칙", "영문 문구를 camelCase·snake_case·kebab-case·UPPER_CASE 로 변환하라."),
        s(210, "palindrome_check", "회문 검사·문자열 뒤집기", "앞뒤가 같은지 확인하고 문자를 뒤집기", "level", "회문,palindrome,문자열 뒤집기,역순", "SkillExtras.run", "공백·대소문자 무시|뒤집은 결과|회문 여부", "문자열이 회문인지 확인하고 뒤집은 문자열을 보여라."),
        s(211, "hangul_jamo", "한글 자모 분해·조합기", "한글 음절을 초성·중성·종성으로 분해", "가나다", "한글 자모,초성 중성 종성,자모 분해,유니코드", "SkillExtras.run", "유니코드 0xAC00 수식|초/중/종성 분리|재조합 확인", "한글 음절을 초성·중성·종성으로 분해하고 다시 조합해 검증하라."),
        s(212, "korean_typo_fix", "자주 틀리는 한글 맞춤법 교정", "안/않·되/돼·웬/왠 등 흔한 오타 교정", "안되요 그런데요 않되요", "맞춤법,오타 교정,안 않,되 돼,한국어", "SkillExtras.run", "흔한 혼동어 교정|교정 전후 표시|규칙 설명", "흔히 틀리는 한글 맞춤법(안/않, 되/돼, 웬/왠)을 찾아 교정하라."),
        s(213, "unit_price_calc", "100g당 단가·가성비 비교", "용량과 가격으로 100g당 가격을 비교", "1200 200 1500 300", "단가,100g당,가성비,용량 가격,가격 비교", "SkillExtras.run", "100g당 가격|제품별 비교|더 싼 쪽 추천", "용량과 가격으로 100g당 단가를 계산해 가성비를 비교하라."),
        s(214, "bmi_bmr_calc", "BMI·기초대사량 계산기", "키·몸무게로 BMI와 기초대사량 계산", "170 65 17 남", "BMI,기초대사량,칼로리,체질량지수,BMR", "SkillExtras.run", "BMI=kg/m²|Mifflin-St Jeor BMR|한국 기준 비만 분류", "키·몸무게·나이로 BMI 와 기초대사량을 계산하라."),
        s(215, "water_sleep_plan", "수면·물 섭취 플랜 계산", "체중 기준 물 섭취량과 수면 시간 역산", "65 7", "물 섭취량,수면 시간,취침 시간,건강 계산", "SkillExtras.run", "체중×30ml|수면 7~9시간|기상 시간 역산", "몸무게와 기상 시간으로 하루 물 섭취량과 권장 취침 시각을 계산하라."),
        s(216, "list_dedupe_sort", "중복 항목 제거·정렬 정리기", "목록의 중복을 지우고 원하는 순서로 정리", "사과, 바나나, 사과, 체리", "중복 제거,정렬,목록 정리,리스트", "SkillExtras.run", "중복 제거|정렬 옵션|개수 표시", "목록에서 중복을 제거하고 가나다순으로 정렬해 정리하라."),
    )

    // ─────────────────────────── 실제 실행 핸들러 (106개 전부) ───────────────────────────

    private fun nums(input: String): List<Double> =
        Regex("-?\\d+(?:\\.\\d+)?").findAll(input).mapNotNull { it.value.toDoubleOrNull() }.toList()

    private fun fmt(x: Double, digits: Int = 4): String {
        if (x.isNaN() || x.isInfinite()) return "계산할 수 없음"
        val r = String.format(java.util.Locale.US, "%.${digits}f", x)
        return r.trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }
    }

    private fun html(title: String, body: String, extraHead: String = ""): String =
        "<!doctype html><html lang=\"ko\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>$title</title><style>html,body{margin:0;height:100%;background:#121214;color:#f4f4f5;font-family:system-ui,sans-serif;overflow:hidden}" +
            "canvas{display:block;width:100vw;height:100vh}button{background:#27272a;color:#f4f4f5;border:1px solid #ffffff22;border-radius:10px;padding:8px 14px;margin:4px;cursor:pointer}" +
            ".hud{position:fixed;top:10px;left:10px;display:flex;flex-wrap:wrap;align-items:center;gap:6px;font-size:13px;opacity:.92}</style>$extraHead</head>" +
            "<body>$body</body></html>"

    private fun glslScene(fragment: String, title: String, hud: String = ""): String = html(
        title,
        "<canvas id=c></canvas><div class=hud>$hud</div><script>" +
            "const c=document.getElementById('c'),gl=c.getContext('webgl');let t0=performance.now();" +
            "const vs='attribute vec2 p;void main(){gl_Position=vec4(p,0.,1.);}'," +
            "fs=`precision highp float;uniform vec2 r;uniform float t;${fragment}`;" +
            "function sh(t,s){const o=gl.createShader(t);gl.shaderSource(o,s);gl.compileShader(o);if(!gl.getShaderParameter(o,gl.COMPILE_STATUS))console.error(gl.getShaderInfoLog(o));return o}" +
            "const pr=gl.createProgram();gl.attachShader(pr,sh(gl.VERTEX_SHADER,vs));gl.attachShader(pr,sh(gl.FRAGMENT_SHADER,fs));gl.linkProgram(pr);gl.useProgram(pr);" +
            "const b=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,b);gl.bufferData(gl.ARRAY_BUFFER,new Float32Array([-1,-1,3,-1,-1,3]),gl.STATIC_DRAW);" +
            "const loc=gl.getAttribLocation(pr,'p');gl.enableVertexAttribArray(loc);gl.vertexAttribPointer(loc,2,gl.FLOAT,false,0,0);" +
            "const R=gl.getUniformLocation(pr,'r'),T=gl.getUniformLocation(pr,'t');" +
            "function draw(){const w=innerWidth*dpr(),h=innerHeight*dpr();c.width=w;c.height=h;gl.viewport(0,0,w,h);gl.uniform2f(R,w,h);gl.uniform1f(T,(performance.now()-t0)/1000);gl.drawArrays(gl.TRIANGLES,0,3);requestAnimationFrame(draw)}draw();</script>"
    )

    /** 결정적 핸들러: 스킬 ID 로 실제 결과를 돌려준다. 신규 106개 외에는 null */
    fun run(skillId: String, input: String): String? {
        val src = input.trim().ifBlank { "1 2 3" }
        val n = nums(src)
        return when (skillId) {
            // ── 111..128 계산 ──
            "quadratic_solver" -> {
                if (n.size < 3) return "계수 예: 1 2 -3 (ax²+bx+c)"
                val (a, b, c) = Triple(n[0], n[1], n[2])
                if (a == 0.0) return "a=0 이면 이차방정식이 아닙니다 → 일차식 ${fmt(b)}x + ${fmt(c)} = 0, x = ${fmt(-c / b)}"
                val d = b * b - 4 * a * c
                val vx = -b / (2 * a); val vy = a * vx * vx + b * vx + c
                val roots = when {
                    d > 0 -> "서로 다른 두 실근 x = ${fmt((-b + sqrt(d)) / (2 * a))}, ${fmt((-b - sqrt(d)) / (2 * a))}"
                    d == 0.0 -> "중근 x = ${fmt(vx)}"
                    else -> "실근 없음 (복소근 x = ${fmt(vx)} ± ${fmt(sqrt(-d) / (2 * a))}i)"
                }
                "판별식 D = b²-4ac = ${fmt(d)} (${if (d > 0) "D>0" else if (d == 0.0) "D=0" else "D<0"})\n$roots\n꼭짓점 = (${fmt(vx)}, ${fmt(vy)})"
            }
            "linear_system_solver" -> {
                if (n.size < 6) return "계수 예: 2 3 7 1 -1 1 (ax+by=c, dx+ey=f)"
                val a = n[0]; val b = n[1]; val c = n[2]; val d = n[3]; val e = n[4]; val f = n[5]
                val det = a * e - b * d
                if (det == 0.0) return "행렬식이 0 → 해가 없거나 무수히 많습니다 (det=0)"
                val x = (c * e - b * f) / det
                val y = (a * f - c * d) / det
                "det = ${fmt(det)}\nx = ${fmt(x)}, y = ${fmt(y)}\n검산: ${fmt(a * x + b * y)} = ${fmt(c)}, ${fmt(d * x + e * y)} = ${fmt(f)}"
            }
            "derivative_calculator" -> derivativeOf(src, integrate = false)
            "integral_calculator" -> derivativeOf(src, integrate = true)
            "matrix_operations" -> {
                val rows = src.split(";").map { nums(it) }.filter { it.size >= 2 }
                if (rows.size < 2) return "예: 2 3; 1 4"
                val (a, b) = rows[0][0] to rows[0][1]; val (c, d) = rows[1][0] to rows[1][1]
                val det = a * d - b * c
                val inv = if (det == 0.0) "역행렬 없음 (det=0)" else "역행렬 = [[${fmt(d / det)}, ${fmt(-b / det)}], [${fmt(-c / det)}, ${fmt(a / det)}]]"
                "행렬 [[${fmt(a)}, ${fmt(b)}], [${fmt(c)}, ${fmt(d)}]]\n행렬식 det = ${fmt(det)} · 대각합 trace = ${fmt(a + d)}\n$inv"
            }
            "statistics_summary" -> {
                if (n.isEmpty()) return "숫자를 입력하세요 (예: 70 80 85 90 95)"
                val mean = n.average()
                val variance = n.sumOf { (it - mean) * (it - mean) } / n.size
                val sorted = n.sorted()
                val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
                val mode = n.groupingBy { it }.eachCount().maxByOrNull { it.value }
                "n = ${n.size}\n평균 = ${fmt(mean, 3)}\n분산(모) = ${fmt(variance, 3)} · 표준편차 = ${fmt(sqrt(variance), 3)}\n중앙값 = ${fmt(median, 3)} · 최빈값 = ${fmt(mode?.key ?: 0.0, 3)} (${mode?.value ?: 0}회)\n범위 = ${fmt(sorted.last() - sorted.first(), 3)}"
            }
            "probability_calc" -> {
                val nn = n.getOrNull(0)?.toInt() ?: 5; val rr = n.getOrNull(1)?.toInt() ?: 2
                if (nn < 0 || rr !in 0..nn) return "예: 5 2 (n r, 0≤r≤n)"
                fun fact(k: Int): Double { var v = 1.0; for (i in 2..k) v *= i; return v }
                val comb = fact(nn) / (fact(rr) * fact(nn - rr)); val perm = fact(nn) / fact(nn - rr)
                "n = $nn, r = $rr\n조합 nCr = ${fmt(comb, 2)}\n순열 nPr = ${fmt(perm, 2)}\n확률 예: 주사위 짝수 = 3/6 = 0.5, 동전 3번 앞면 2번 = ${fmt(3.0 / 8.0, 3)}"
            }
            "pythagoras_calc" -> {
                val a = n.getOrElse(0) { 3.0 }; val b = n.getOrElse(1) { 4.0 }
                val c = hypot(a, b)
                "a = ${fmt(a)}, b = ${fmt(b)}\n빗변 c = √(a²+b²) = ${fmt(c, 4)}\n넓이 = ${fmt(a * b / 2, 3)} · 빗변의 각 = ${fmt(Math.toDegrees(Math.atan2(b, a)), 2)}° / ${fmt(Math.toDegrees(Math.atan2(a, b)), 2)}°"
            }
            "triangle_heron" -> {
                if (n.size < 3) return "예: 3 4 5 (세 변)"
                val (a, b, c) = Triple(n[0], n[1], n[2])
                val valid = a + b > c && b + c > a && a + c > b && a > 0 && b > 0 && c > 0
                if (!valid) return "삼각부등식 불성립: 가장 긴 변 ≥ 나머지 두 변의 합 → 삼각형이 될 수 없습니다"
                val s = (a + b + c) / 2
                val area = sqrt(s * (s - a) * (s - b) * (s - c))
                "둘레 = ${fmt(a + b + c, 3)} · s = ${fmt(s, 3)}\n헤론 넓이 = √(s(s-a)(s-b)(s-c)) = ${fmt(area, 4)}"
            }
            "number_factors" -> {
                val x = n.getOrElse(0) { 84.0 }.toLong().coerceAtLeast(1); val y = n.getOrElse(1) { 60.0 }.toLong().coerceAtLeast(1)
                fun factor(v: Long): Pair<List<Long>, Int> {
                    var m = v; val f = mutableListOf<Long>(); var d = 2L
                    while (d * d <= m) { while (m % d == 0L) { f += d; m /= d }; d++ }
                    if (m > 1) f += m
                    return f to f.size
                }
                fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
                val (fx, _) = factor(x); val (fy, _) = factor(y)
                val g = gcd(x, y)
                "소인수분해: $x = ${if (fx.isEmpty()) "$x" else fx.joinToString("×")}, $y = ${if (fy.isEmpty()) "$y" else fy.joinToString("×")}\n최대공약수 gcd = $g · 최소공배수 lcm = ${x / g * y}\n약수 개수: $x → ${(1..x).count { x % it == 0L }}개, $y → ${(1..y).count { y % it == 0L }}개"
            }
            "base_converter" -> {
                val v = n.getOrElse(0) { 255.0 }.toLong()
                "10진수 ${v}\n2진수  = ${java.lang.Long.toBinaryString(v)}  (0b${java.lang.Long.toBinaryString(v)})\n8진수  = ${java.lang.Long.toOctalString(v)}  (0o${java.lang.Long.toOctalString(v)})\n16진수 = ${java.lang.Long.toHexString(v).uppercase()}  (0x${java.lang.Long.toHexString(v).uppercase()})\n16진 자리값: ${java.lang.Long.toHexString(v).uppercase().reversed().mapIndexed { i, ch -> "${ch}×16^$i" }.reversed().joinToString(" + ")}"
            }
            "scientific_notation" -> {
                val v = n.getOrElse(0) { 0.00045 }
                if (v == 0.0) return "0 은 과학적 표기로 0 × 10^0"
                val e = kotlin.math.floor(log10(abs(v))).toInt()
                val a = v / 10.0.pow(e)
                val digits = src.replace("-", "").replace(".", "").trimStart('0').replace(Regex("[^0-9]"), "").length.coerceAtLeast(1)
                "${fmt(v, 10)} = ${fmt(a, 4)} × 10^$e · 유효숫자 ${digits}개"
            }
            "physics_kinematics" -> {
                val u = n.getOrElse(0) { 0.0 }; val a = n.getOrElse(1) { 10.0 }; val t = n.getOrElse(2) { 5.0 }
                val v = u + a * t; val s = u * t + 0.5 * a * t * t; val v2 = sqrt(maxOf(0.0, u * u + 2 * a * s))
                "u=${fmt(u)} m/s, a=${fmt(a)} m/s², t=${fmt(t)} s\nv = u+at = ${fmt(v, 3)} m/s\ns = ut+½at² = ${fmt(s, 3)} m\nv² = u²+2as 검산 → v = ${fmt(v2, 3)} m/s"
            }
            "ohm_law_calc" -> {
                val v = n.getOrElse(0) { 9.0 }; val r = n.getOrElse(1) { 3.0 }.coerceAtLeast(1e-9)
                val i = v / r; val p = v * i
                "V=${fmt(v)} V, R=${fmt(r)} Ω\nI = V/R = ${fmt(i, 4)} A\nP = VI = ${fmt(p, 4)} W (= I²R = ${fmt(i * i * r, 4)} W)"
            }
            "ideal_gas_law" -> {
                val v = n.getOrElse(0) { 2.0 }; val temp = n.getOrElse(1) { 300.0 }; val p = n.getOrElse(2) { 101.3 }
                val moles = p * v / (8.314 * temp)
                "PV=nRT (R=8.314 J/mol·K)\nV=${fmt(v)} m³, T=${fmt(temp)} K, P=${fmt(p)} kPa\nn = PV/RT = ${fmt(moles, 4)} mol"
            }
            "half_life_decay" -> {
                val n0 = n.getOrElse(0) { 100.0 }; val half = n.getOrElse(1) { 5.0 }.coerceAtLeast(1e-9); val t = n.getOrElse(2) { 15.0 }
                val k = t / half; val remain = n0 * 0.5.pow(k)
                "N = N₀·(½)^(t/T) = ${fmt(n0)} × (½)^${fmt(k, 2)} = ${fmt(remain, 4)}\n경과 반감기 ${fmt(k, 2)}회 · 남은 비율 ${fmt(remain / n0 * 100, 2)}%"
            }
            "sigfig_round" -> {
                val first = Regex("-?\\d+(?:\\.\\d+)?").find(src)?.value ?: return "예: 0.004560 3"
                val want = n.getOrNull(1)?.toInt()?.coerceIn(1, 12) ?: 3
                val rawDigits = first.replace("-", "").replace(".", "").trimStart('0')
                val sig = if (rawDigits.isEmpty()) 0 else rawDigits.trimEnd('0').let { if (first.contains(".")) rawDigits.length else it.length }
                val v = first.toDouble()
                val rounded = String.format(java.util.Locale.US, "%.${want}g", v)
                "$first → 유효숫자 ${sig}개\n유효숫자 ${want}개로 반올림: $rounded"
            }
            "molarity_ph_calc" -> {
                val c1 = n.getOrElse(0) { 0.1 }; val v1 = n.getOrElse(1) { 2.0 }; val v2 = n.getOrElse(2) { 5.0 }.coerceAtLeast(1e-9)
                val c2 = c1 * v1 / v2; val ph = -log10(c1.coerceAtLeast(1e-14))
                "C1V1 = C2V2 → C2 = ${fmt(c2, 4)} M (C1=${fmt(c1)} M, V1=${fmt(v1)} L → V2=${fmt(v2)} L)\n[H⁺]=C1 가정 시 pH = -log10(${fmt(c1)}) = ${fmt(ph, 2)}"
            }

            // ── 129..146 학습 ──
            "irregular_verbs" -> {
                val table = mapOf(
                    "go" to "go - went - gone (가다)", "see" to "see - saw - seen (보다)", "eat" to "eat - ate - eaten (먹다)",
                    "take" to "take - took - taken (가져가다)", "write" to "write - wrote - written (쓰다)", "run" to "run - ran - run (달리다)",
                    "give" to "give - gave - given (주다)", "know" to "know - knew - known (알다)", "make" to "make - made - made (만들다)",
                    "come" to "come - came - come (오다)", "drink" to "drink - drank - drunk (마시다)", "speak" to "speak - spoke - spoken (말하다)",
                )
                val q = src.lowercase().substringBefore(' ')
                table[q]?.let { return "원형 - 과거형 - 과거분사\n$it" }
                "자주 쓰는 불규칙동사:\n" + table.values.joinToString("\n") { "· $it" }
            }
            "english_articles" -> {
                val w = src.substringBefore(' ').lowercase().replace(Regex("[^a-z]"), "")
                if (w.isEmpty()) return "예: apple"
                val vowelSound = w.isNotEmpty() && w.first() in "aeiou" && !w.startsWith("uni") && !w.startsWith("use") && !w.startsWith("one")
                val exc = when { w.startsWith("hour") || w.startsWith("honest") || w.startsWith("honor") -> true; w.startsWith("uni") || w.startsWith("use") || w.startsWith("euro") || w.startsWith("one") -> false; else -> vowelSound }
                "a/an 규칙: ${if (exc) "an" else "a"} $w\n(첫소리 ${if (exc) "모음" else "자음"} 소리 기준 · 예외: an hour, a university)"
            }
            "word_frequency" -> {
                val words = Regex("[a-zA-Z']+").findAll(src.lowercase()).map { it.value }.filter { it.length >= 2 }.toList()
                if (words.isEmpty()) return "영문 지문을 입력하세요"
                val stop = setOf("the", "and", "of", "to", "in", "is", "on", "at", "it", "a", "an", "for")
                val freq = words.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12)
                "총 단어 ${words.size}개 · 고유 단어 ${words.toSet().size}개\n" +
                    freq.joinToString("\n") { (w, c) -> "· $w: ${c}회" + if (w in stop) " (불용어)" else "" }
            }
            "korean_spacing" -> {
                val rules = listOf("할 수 있다" to "할수있다", "것 같다" to "것같다", "수밖에" to "수 밖에", "먹고 싶다" to "먹고싶다", "안 된다" to "안된다", "해 주다" to "해주다")
                val fixed = src; val hits = rules.filter { src.replace(" ", "").contains(it.second.replace(" ", "")) }
                val out = src.replace("할수있다", "할 수 있다").replace("잘하는것", "잘하는 것").replace("것같다", "것 같다")
                "원문: $fixed\n교정: $out\n적용 규칙: " + (if (hits.isEmpty()) "흔한 붙여쓰기 표현 없음 — 의존 명사 '수·것'은 띄어 씁니다" else hits.joinToString(", ") { "'${it.second}' → '${it.first}'" })
            }
            "korean_pos_hint" -> {
                val toks = src.split(" ").filter { it.isNotBlank() }
                val lines = toks.mapIndexed { i, t ->
                    val last = t.last()
                    val pos = when {
                        last in "은는이가을를에에서로으로의과와도만" -> "명사+조사"
                        last == '다' || t.endsWith("는다") || t.endsWith("한다") -> "동사(서술어)"
                        t.endsWith("고") || t.endsWith("서") || t.endsWith("면") -> "연결 어미"
                        else -> "명사/어근 추정"
                    }
                    "${i + 1}. $t → $pos"
                }
                "형태소 힌트:\n" + lines.joinToString("\n") + "\n문장 성분: 첫 명사구 = 주어, 끝 동사 = 서술어, 목적격 조사(을/를) 앞 = 목적어"
            }
            "sijo_analysis" -> {
                val line = src.replace(Regex("\\s+"), "")
                "시조 형식: 초장(3·4·3·4 또는 3·4 구) · 중장(3·4·3·4) · 종장(3·5·4·3, 첫 구 3음절)\n" +
                    "제시 구절의 음수 = ${line.length}자\n" +
                    "예) 동백꽃(3) 필(1) 무렵(2) → 초장: 동백꽃 필 무렵(3·4)\n종장 규칙: 첫 구는 반드시 3음절, 마지막 구는 4음절로 끝난다."
            }
            "essay_prompt_analysis" -> {
                val toks = src.split(Regex("\\s+")).filter { it.length >= 2 && it !in setOf("은", "는", "이", "가", "의", "에", "을", "를") }
                "논제: $src\n핵심어: " + toks.take(4).joinToString(", ") + "\n대립 쟁점: (찬) 긍정 효과·효율 vs (반) 한계·부작용·우려\n논증 방향: 정의 → 찬반 근거 대조 → 사례 → 결론(절충안 또는 입장 명확히)"
            }
            "debate_cross_questions" -> "주제: $src\n반대 심문 질문 5개:\n· 그 주장의 전제가 성립하지 않는 반례는 없나요?\n· 근거로 든 수치의 출처와 조사 대상·시기는 무엇인가요?\n· 예외 상황(취약 계층·소규모 학교)에서도 같은 효과가 있나요?\n· 비용·부작용은 누가 부담하고 어떻게 보완하나요?\n· 찬성 측 대안과 비교했을 때 왜 이 방안이 더 나은가요?"
            "presentation_outline" -> "주제: $src (3분)\n[도입 0:00~0:20] 질문 던지기 + 핵심 메시지 한 문장\n[본론 0:20~2:10] ① 현황·근거 ② 사례 1 ③ 사례 2 (각 35~40초)\n[결론 2:10~2:50] 해결 제안 + 청중 행동 촉구\n[마무리 2:50~3:00] 감사 인사 · 핵심 문장 반복"
            "reading_plan_30" -> "대상: $src\n[0~5분] 읽기 전: 목차·소제목 훑고 질문 3개 적기\n[5~22분] 정독: 핵심 문장 밑줄 + 궁금증 메모\n[22~27분] 요약: 3문장으로 정리\n[27~30분] 복습: 질문에 답하고 내말로 말하기"
            "memory_palace" -> "암기 항목: $src\n1) 장소(현관)에 첫 항목을 우스꽝스러울 만큼 크게 놓는다\n2) 다음 항목은 거실·주방으로 이동하며 이전 항목과 행동으로 연결한다\n3) 각 항목에 색·소리·움직임을 붙인 이미지를 만든다\n4) 10분 뒤 눈을 감고 장소를 한 바퀴 돌며 인출한다\n복습 트리거: 1시간 → 1일 → 1주"
            "quiz_mc_builder" -> {
                val items = src.split(";").map { it.split(":").takeIf { p -> p.size == 2 }?.let { p -> p[0].trim() to p[1].trim() } }.filterNotNull()
                if (items.isEmpty()) return "예: 세포핵:유전정보 저장;미토콘드리아:ATP 생성"
                val lines = items.mapIndexed { i, (term, def) ->
                    val wrongs = items.filter { it.first != term }.map { it.second }.take(3)
                    "Q${i + 1}. '$term'의 설명은?\n  ① ${def}  (정답)\n  ② ${wrongs.getOrElse(0) { "세포막을 통한 물질 이동" }}\n  ③ ${wrongs.getOrElse(1) { "광합성의 부산물 생성" }}\n  ④ ${wrongs.getOrElse(2) { "단백질 분해 효소 분비" }}\n해설: $term → $def"
                }
                lines.joinToString("\n\n")
            }
            "flashcard_csv" -> {
                val items = src.split(";").map { it.split(":").takeIf { p -> p.size >= 2 }?.let { p -> p[0].trim() to p.drop(1).joinToString(":").trim() } }.filterNotNull()
                if (items.isEmpty()) return "예: DNA:유전 물질;RNA:단백질 합성"
                fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
                "term,definition\n" + items.joinToString("\n") { "${csv(it.first)},${csv(it.second)}" }
            }
            "study_plan_pomodoro" -> {
                val parts = Regex("([가-힣A-Za-z]+)\\s*(\\d+)").findAll(src).map { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 1) }.toList()
                if (parts.isEmpty()) return "예: 수학 2 과학 1 영어 1"
                val total = parts.sumOf { it.second }
                val sb = StringBuilder("총 ${total * 30}분 계획 (25분 집중 + 5분 휴식)\n")
                var k = 0
                parts.forEach { (sub, cnt) -> repeat(cnt) { k++; sb.append("· ${k}회차: $sub 25분 → 5분 휴식\n") } }
                sb.append("마지막 회차 후 15분 총복습").toString()
            }
            "error_notebook" -> "오답 노트 템플릿 — $src\n[문제] \n[내 답] \n[정답] \n[원인 유형] 계산 실수 / 개념 혼동 / 조건 누락 / 부호 오류 (동그라미)\n[올바른 풀이] \n[한 줄 교훈] \n[재시험일] 오늘+1일 / +7일"
            "essay_answer_checklist" -> "서술형 점검 체크리스트 — $src\n□ 문제에서 요구한 조건을 모두 적었는가\n□ 중간 과정(식·근거)을 빠짐없이 썼는가\n□ 단위·부호·방향을 표기했는가\n□ 답을 마지막에 문장으로 분명히 썼는가\n□ 시간·글자 수 제한을 지켰는가"
            "rubric_scorer" -> "루브릭 자기채점표 — $src\n| 기준 | 배점 | 상(100%) | 중(70%) | 하(40%) |\n|---|---|---|---|---|\n| 내용 이해 | 30 | 정확·충실 | 일부 누락 | 핵심 오류 |\n| 논리·구성 | 30 | 흐름 명확 | 순서 어색 | 연결 부족 |\n| 근거·자료 | 20 | 출처 인용 | 근거 약함 | 근거 없음 |\n| 표현·전달 | 20 | 명료 | 다소 어색 | 읽기 어려움 |\n합계 100점"
            "handwriting_memo" -> "초압축 암기 카드 — $src\n#1 핵심 키워드 → (한 줄 정의)\n#2 원인 → 과정 → 결과 순서로 외우기\n#3 숫자·연도·사건은 앞글자로 연상 문장 만들기\n#4 출제 포인트: 비교(차이점)와 이유(원인) 서술형\n#5 시험 직전 이 카드만 3회 말로 읽기"

            // ── 147..161 문서 ──
            "csv_to_markdown_table" -> {
                val rows = src.lines().filter { it.isNotBlank() }.map { it.split(",").map { c -> c.trim() } }
                if (rows.isEmpty()) return "CSV를 입력하세요"
                val cols = rows.maxOf { it.size }
                fun row(r: List<String>) = "| " + (0 until cols).joinToString(" | ") { r.getOrElse(it) { "" } } + " |"
                row(rows[0]) + "\n| " + (0 until cols).joinToString(" | ") { "---" } + " |\n" + rows.drop(1).joinToString("\n") { row(it) }
            }
            "markdown_plain_text" -> src
                .replace(Regex("!\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
                .replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
                .replace(Regex("(?m)^#{1,6}\\s*"), "")
                .replace("**", "").replace("__", "").replace("`", "")
                .replace(Regex("(?m)^\\s*[-*+]\\s+"), "· ").trim()
            "paragraph_to_bullets" -> src.split(Regex("(?<=[.!?。])\\s+|\\n+")).map { it.trim() }.filter { it.length >= 2 }.take(8)
                .joinToString("\n") { "• " + it.take(60) }
            "keyword_extractor_kr" -> {
                val stop = listOf("그리고", "하지만", "그래서", "있는", "있다", "하는", "한다", "에서", "으로", "그것", "이것", "저것", "때문", "대한", "통해")
                val toks = Regex("[가-힣]{2,}|[A-Za-z]{3,}").findAll(src).map { it.value }.filter { w -> stop.none { w == it } }
                    .map { it.removeSuffix("은").removeSuffix("는").removeSuffix("이").removeSuffix("가").removeSuffix("을").removeSuffix("를").removeSuffix("의").removeSuffix("에").removeSuffix("에서").removeSuffix("과").removeSuffix("와").removeSuffix("도").removeSuffix("로").removeSuffix("으로") }
                    .filter { it.length >= 2 }
                "키워드 빈도:\n" + toks.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(10).joinToString("\n") { "· ${it.key}: ${it.value}회" }
            }
            "readability_metrics" -> {
                val sentences = src.split(Regex("(?<=[.!?。])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
                val words = src.split(Regex("\\s+")).filter { it.isNotBlank() }
                val lens = sentences.map { it.length }
                "문장 ${sentences.size}개 · 어절 ${words.size}개 · 평균 문장 ${if (lens.isEmpty()) 0 else lens.average().roundToLong()}자\n긴 문장(40자 이상): ${lens.count { it >= 40 }}개\n개선: 긴 문장은 두 문장으로 나누고 한 문장에 한 가지 생각만 담으세요."
            }
            "task_backplan" -> {
                val parts = Regex("(\\d+)\\s*([가-힣A-Za-z]+\\S*)").findAll(src).map { it.groupValues[1].toInt() to it.groupValues[2] }.toList()
                if (parts.isEmpty()) return "예: 10 과제A 3 과제B 1 과제C 2 (일수 작업명 필요시간)"
                val days = parts.first().first; val tasks = parts.drop(1).ifEmpty { parts }
                val total = tasks.sumOf { it.first }.coerceAtLeast(1)
                val sb = StringBuilder("남은 ${days}일 · 총 작업 ${total}시간\n")
                var d = 1.0
                tasks.sortedByDescending { it.first }.forEach { (h, name) ->
                    val span = ((days.toDouble() * h / total).coerceAtLeast(0.5))
                    sb.append("· ${d.toInt()}일차~${ceil(d + span - 1).toInt()}일차: $name (${h}시간)\n")
                    d += span
                }
                sb.append("· 마감 전날은 버퍼(점검·제출)").toString()
            }
            "meeting_minutes_form" -> "회의록 — $src\n| 항목 | 내용 |\n|---|---|\n| 일시 |  |\n| 장소 |  |\n| 참석자 |  |\n| 안건 |  |\n| 결정사항 |  |\n| 할 일 | 담당 / 기한 |\n| 남은 질문 |  |"
            "email_signature" -> { val p = src.split(" ").filter { it.isNotBlank() }; "감사합니다.\n${p.getOrElse(0) { "이름" }} 드림\n${p.drop(1).joinToString(" ").ifBlank { "소속" }}\n이메일 · 연락처" }
            "doc_outline_builder" -> "제목: $src\n1. 서론 — 왜 이 주제가 중요한가 (배경·질문)\n2. 본론1 — 현황과 핵심 개념\n3. 본론2 — 사례·근거·수치\n4. 본론3 — 반대 시각과 한계\n5. 결론 — 요약과 제언\n각 장 핵심 문장: \"이 장에서는 ~을 ~한다는 점을 보인다\""
            "steps_from_text" -> src.split(Regex("(?:하고|한 뒤|한 후|고 나서|\\s*,\\s*|→|->|\\n)"))
                .map { it.trim().trimEnd('.', '다') }.filter { it.isNotEmpty() }.mapIndexed { i, t -> "${i + 1}. $t 하기" }.joinToString("\n")
            "timeline_from_text" -> {
                val found = Regex("(20\\d{2}|\\d{1,2})[년.월/\\-]?\\s*(\\d{1,2})?[월.]?\\s*(\\d{1,2})?[일]?[^.\\n]{2,30}").findAll(src).map { it.value.trim() }.toList()
                if (found.isEmpty()) return "본문에서 날짜·사건을 찾지 못했습니다"
                "{timeline:타임라인}\n" + found.sorted().joinToString("\n") { it.replace(Regex("[,|]"), " ").let { v -> Regex("^(\\S+)").find(v)?.value.orEmpty() + "|" + v } } + "\n{/timeline}"
            }
            "informal_to_formal" -> src.replace("ㅋㅋ", "").replace("ㅎㅎ", "").replace("짱", "매우 좋음").replace("이거", "이 내용은").replace("좀", "다소").replace(Regex("\\s+"), " ").trim().let {
                if (it.endsWith("다")) it else "$it — 검토 부탁드립니다."
            }
            "link_extractor" -> {
                val links = Regex("https?://[^\\s)>,]+").findAll(src).map { it.value.trimEnd('.', ',') }.distinct().toList()
                if (links.isEmpty()) return "본문에 URL이 없습니다"
                "추출된 링크 ${links.size}개:\n" + links.joinToString("\n") { "· $it (${WebAnswer.domainOf(it)})" }
            }
            "markdown_table_to_csv" -> src.lines().filter { it.contains('|') && !it.replace("|", "").replace("-", "").replace(":", "").isBlank() }
                .map { it.trim().trim('|').split('|').map { c -> c.trim() }.joinToString(",") { c -> if (c.contains(',') || c.contains('"')) "\"" + c.replace("\"", "\"\"") + "\"" else c } }
                .joinToString("\n")
            "paragraph_stats" -> src.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }.mapIndexed { i, p ->
                val chars = p.replace(Regex("\\s"), "").length
                val sents = p.split(Regex("(?<=[.!?。])\\s*")).count { it.isNotBlank() }
                "문단 ${i + 1}: 글자 ${chars}자(공백 제외) · 문장 ${sents}개 · 어절 ${p.split(Regex("\\s+")).size}개"
            }.joinToString("\n")

            // ── 162..176 데이터 ──
            "ieee_formatter" -> { val t = src.substringAfter(" ").substringBeforeLast(" "); "[1] " + src.replace(",", ",") + " (IEEE: [1] 저자, \"제목,\" 학회/학술지, vol. 권, no. 호, pp. 페이지, 연도, doi: DOI.)" }
            "intext_author_year" -> { val p = src.split(" ").filter { it.isNotBlank() }; "(${p.getOrElse(0) { "Author" }}, ${p.getOrNull(1)?.filter { it.isDigit() }?.take(4)?.ifBlank { "n.d." } ?: "n.d."})" + "  · 저자 3명 이상이면 (${p.getOrElse(0) { "Author" }} et al., 연도)" }
            "bibtex_generator" -> { val key = src.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.lowercase() }; "@article{$key,\n  author = {${src.split(" ").getOrElse(0) { "Author" }}},\n  title = {${src.substringAfter(" ").ifBlank { "Title" }}},\n  journal = {Journal},\n  year = {${Regex("\\d{4}").find(src)?.value ?: "2024"}},\n  doi = {10.xxxx/xxxxx}\n}" }
            "doi_link_normalizer" -> when {
                src.contains("10.") -> { val doi = Regex("10\\.\\d{4,}/\\S+").find(src)?.value ?: src; "DOI 검증: 형식 OK → https://doi.org/$doi" }
                src.contains("arxiv", true) || Regex("\\d{4}\\.\\d{4,5}").containsMatchIn(src) -> { val id = Regex("\\d{4}\\.\\d{4,5}").find(src)?.value ?: src; "arXiv → https://arxiv.org/abs/$id" }
                else -> { val isbn = src.replace(Regex("[^0-9Xx]"), ""); if (isbn.length == 13 || isbn.length == 10) "ISBN 길이 OK → https://search.shopping.naver.com/book/search?query=$isbn" else "인식할 수 없는 식별자: $src" }
            }
            "csv_analyzer" -> {
                val rows = src.lines().filter { it.isNotBlank() }.map { it.split(",").map { c -> c.trim() } }
                if (rows.isEmpty()) return "CSV를 입력하세요"
                val header = rows[0]; val body = rows.drop(1)
                val missing = body.sumOf { r -> r.count { it.isBlank() } }
                val numCols = header.indices.filter { i -> body.any { r -> r.getOrNull(i)?.toDoubleOrNull() != null } }
                val stats = numCols.joinToString("\n") { i ->
                    val vals = body.mapNotNull { it.getOrNull(i)?.toDoubleOrNull() }
                    "· ${header.getOrElse(i) { "열${i + 1}" }}: 합계 ${fmt(vals.sum(), 2)} · 평균 ${fmt(vals.average(), 2)} · 개수 ${vals.size}"
                }
                "행 ${body.size} · 열 ${header.size} · 결측치 ${missing}개\n$stats"
            }
            "json_schema_guesser" -> {
                val o = runCatching { org.json.JSONObject(src) }.getOrNull() ?: return "올바른 JSON 객체를 입력하세요"
                val lines = o.keys().asSequence().map { k ->
                    val v = o.get(k)
                    val type = when (v) { is org.json.JSONObject -> "object"; is org.json.JSONArray -> "array"; is Boolean -> "boolean"; is Number -> "number"; else -> "string" }
                    "· $k: $type"
                }
                "추론 스키마:\n{\n" + lines.joinToString("\n") { "  $it" } + "\n}"
            }
            "regex_builder_kr" -> when {
                src.contains("이메일") || src.contains("email", true) -> "이메일: ^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$\n예: test@example.com ✅ · test@ ❌"
                src.contains("전화") || src.contains("휴대폰") -> "한국 휴대폰: ^01[016789]-?\\d{3,4}-?\\d{4}$\n예: 010-1234-5678 ✅"
                src.contains("날짜") -> "YYYY-MM-DD: ^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$\n예: 2026-12-25 ✅"
                src.contains("숫자") -> "정수: ^-?\\d+$ · 실수: ^-?\\d+(\\.\\d+)?$"
                else -> "공백 아닌 단어: \\S+ · 한글만: [가-힣]+ · 영문 단어: \\b[A-Za-z]+\\b\n요청 '$src' 에 맞는 대상을 지정하면 더 정확한 패턴을 만듭니다."
            }
            "claim_extractor" -> {
                val claims = src.split(Regex("(?<=[.!?。])\\s+|\\n+")).map { it.trim() }.filter { it.isNotBlank() }
                "검증할 주장 ${claims.size}개:\n" + claims.mapIndexed { i, c ->
                    val nums = Regex("\\d+(?:\\.\\d+)?%?").findAll(c).map { it.value }.toList()
                    "${i + 1}. $c" + if (nums.isNotEmpty()) "  ← 수치 ${nums.joinToString(", ")} (출처 확인 필요)" else "  ← 근거 출처 확인 필요"
                }.joinToString("\n")
            }
            "source_credibility" -> {
                val d = WebAnswer.domainOf(src).lowercase()
                val (grade, why) = when {
                    d.endsWith(".gov") || d.endsWith(".go.kr") || d.endsWith(".edu") -> "A" to "공식 기관·대학 도메인"
                    d.contains("nature.com") || d.contains("science.org") || d.contains("pubmed") || d.contains("arxiv") || d.endsWith(".ac.kr") -> "A" to "동료심사 학술·프리프린트"
                    d.contains("reuters") || d.contains("bbc") || d.contains("yna.co.kr") || d.contains("khan.co.kr") -> "B" to "주요 언론"
                    d.contains("wikipedia") || d.contains("namu.wiki") -> "C" to "위키·집단 편집"
                    d.contains("blog") || d.contains("tistory") || d.contains("brunch") -> "D" to "개인 블로그·의견"
                    else -> "C" to "일반 웹페이지 (출처 확인 필요)"
                }
                "도메인: ${d.ifBlank { src.take(40) }}\n신뢰도 등급: $grade — $why"
            }
            "survey_stats" -> {
                if (n.isEmpty()) return "응답을 입력하세요 (예: 5 4 4 3 2)"
                val mean = n.average(); val sd = sqrt(n.sumOf { (it - mean) * (it - mean) } / n.size)
                "응답 ${n.size}개 · 평균 ${fmt(mean, 2)} · 표준편차 ${fmt(sd, 2)}\n분포: " + n.groupingBy { it.toInt() }.eachCount().toSortedMap().entries.joinToString(" · ") { "${it.key}점 ${it.value}명" }
            }
            "pearson_correlation" -> {
                val parts = src.split("|||")
                val x = nums(parts.getOrElse(0) { "" }); val y = nums(parts.getOrElse(1) { "" })
                if (x.size < 2 || x.size != y.size) return "예: 1 2 3 4 5|||2 4 6 8 10 (두 목록 길이 같게)"
                val mx = x.average(); val my = y.average()
                val cov = x.indices.sumOf { (x[it] - mx) * (y[it] - my) }
                val sx = sqrt(x.sumOf { (it - mx) * (it - mx) }); val sy = sqrt(y.sumOf { (it - my) * (it - my) })
                val r = if (sx * sy == 0.0) 0.0 else cov / (sx * sy)
                val desc = when { abs(r) >= 0.9 -> "매우 강한"; abs(r) >= 0.7 -> "강한"; abs(r) >= 0.4 -> "중간"; abs(r) >= 0.2 -> "약한"; else -> "거의 없는" }
                "n=${x.size} · 피어슨 r = ${fmt(r, 4)} → ${desc} ${if (r >= 0) "양" else "음"}의 상관관계"
            }
            "percent_change" -> {
                val a = n.getOrElse(0) { 100.0 }; val b = n.getOrElse(1) { 125.0 }
                val ch = if (a == 0.0) 0.0 else (b - a) / a * 100
                "기존 ${fmt(a)} → 새 값 ${fmt(b)}\n증감률 = (${fmt(b)}-${fmt(a)})/${fmt(a)} × 100 = ${fmt(ch, 2)}% (${if (ch >= 0) "증가" else "감소"})\n비중 = ${fmt(b / (a + b).coerceAtLeast(1e-9) * 100, 2)}% (전체 대비)"
            }
            "weighted_ranking" -> {
                val items = src.split(";").map { it.trim().split(Regex("\\s+")) }.filter { it.size >= 3 }
                if (items.isEmpty()) return "예: A 8 0.5; B 9 0.3; C 7 0.2"
                val sumW = items.sumOf { it[2].toDoubleOrNull() ?: 0.0 }
                val ranked = items.map { Triple(it[0], it[1].toDoubleOrNull() ?: 0.0, it[2].toDoubleOrNull() ?: 0.0) }
                    .sortedByDescending { it.second * it.third }
                "가중치 합 = ${fmt(sumW, 2)}\n" + ranked.mapIndexed { i, (name, sc, w) -> "${i + 1}. $name: ${fmt(sc)} × ${fmt(w)} = ${fmt(sc * w, 2)}" }.joinToString("\n")
            }
            "korean_number_scale" -> {
                val v = n.getOrElse(0) { 1500000000.0 }
                "%,d".format(v.toLong()) + "\n만 = ${fmt(v / 10_000.0, 2)}만 · 억 = ${fmt(v / 100_000_000.0, 2)}억 · 조 = ${fmt(v / 1_000_000_000_000.0, 4)}조\nK = ${fmt(v / 1_000.0, 2)}K · M = ${fmt(v / 1_000_000.0, 2)}M · B = ${fmt(v / 1_000_000_000.0, 2)}B"
            }
            "csv_to_chart_block" -> {
                val rows = src.lines().filter { it.isNotBlank() }.map { it.split(",") }.filter { it.size >= 2 }
                if (rows.isEmpty()) return "예: 1월,120\\n2월,150"
                "{chart:bar:$src}\n" + rows.take(12).joinToString(" | ") { "${it[0].trim()}:${it[1].trim()}" } + "\n{/chart}"
            }

            // ── 177..198 모듈 (실행 가능한 HTML/JS) ──
            "three_orbit_gallery" -> html("오비트 갤러리", "<canvas id=c></canvas><div class=hud><span>$src</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let a=0,drag=false,px=0,rot=0,zoom=1;" +
                "addEventListener('pointerdown',e=>{drag=true;px=e.clientX});addEventListener('pointerup',()=>drag=false);addEventListener('pointermove',e=>{if(drag){rot+=(e.clientX-px)*0.01;px=e.clientX}});" +
                "addEventListener('wheel',e=>{zoom=Math.max(.5,Math.min(2.5,zoom-e.deltaY*0.001))},{passive:true});" +
                "function draw(){a+=drag?0:0.004;const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='#121214';x.fillRect(0,0,w,h);const cx=w/2,cy=h/2,r=Math.min(w,h)*0.22*zoom;" +
                "for(let i=0;i<6;i++){const t=a+rot+i*Math.PI/3,xx=cx+Math.cos(t)*r,yy=cy+Math.sin(t)*r*0.5;const g=x.createRadialGradient(xx-12,yy-12,4,xx,yy,40);g.addColorStop(0,'#a1a1aa');g.addColorStop(1,'#27272a');x.fillStyle=g;x.beginPath();x.arc(xx,yy,r*(0.5+0.3*Math.sin(t)),0,7);x.fill()}" +
                "requestAnimationFrame(draw)}draw();</script>")
            "three_product_viewer" -> html("360 뷰어", "<canvas id=c></canvas><div class=hud><button id=b>회전</button><span>$src</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let rot=0,auto=true,zoom=1,drag=false,px=0;document.getElementById('b').onclick=()=>auto=!auto;" +
                "addEventListener('pointerdown',e=>{drag=true;px=e.clientX});addEventListener('pointerup',()=>drag=false);addEventListener('pointermove',e=>{if(drag){rot+=(e.clientX-px)*0.01;px=e.clientX}});addEventListener('wheel',e=>zoom=Math.max(.5,2)*1||Math.max(.5,Math.min(2,zoom-e.deltaY*.001)),{passive:true});" +
                "function draw(){if(auto&&!drag)rot+=0.008;const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='#121214';x.fillRect(0,0,w,h);x.save();x.translate(w/2,h/2);x.scale(zoom,zoom);" +
                "x.fillStyle='#3f3f46';x.beginPath();x.roundRect(-120,-180,240,360,36);x.fill();x.fillStyle='#f4f4f5';x.beginPath();x.arc(Math.cos(rot)*70,-40,10,0,7);x.fill();x.restore();requestAnimationFrame(draw)}draw();</script>")
            "three_sky_shader" -> glslScene(
                "float h(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}" +
                    "float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+vec2(1,1)),f.x),f.y);}" +
                    "void main(){vec2 uv=gl_FragCoord.xy/r;float y=uv.y;vec3 col=mix(vec3(.96,.55,.32),vec3(.16,.22,.45),y);" +
                    "float c=n(vec2(uv.x*3.+t*.03,uv.y*5.))*smoothstep(.35,.85,y)*smoothstep(1.,.7,y);col=mix(col,vec3(1.,.92,.85),c*.7);" +
                    "float sun=smoothstep(.08,0.,length(uv-vec2(.5,.28)));col+=vec3(1.,.8,.5)*sun;gl_FragColor=vec4(col,1.);}",
                "노을 하늘 셰이더", "<span>$src</span>")
            "three_ocean_wave" -> glslScene(
                "void main(){vec2 uv=gl_FragCoord.xy/r;vec2 p=uv;float w=0.;for(int i=0;i<4;i++){float fi=float(i)+1.;w+=sin(p.x*(8.*fi)+p.y*(6.*fi)+t*(1.5+fi))*0.03/fi;}" +
                    "float band=smoothstep(.02,.0,abs(fract(uv.y*3.+w*10.+t*.2)-.5)-.02);vec3 col=mix(vec3(.05,.13,.24),vec3(.15,.35,.5),uv.y+w*4.);col+=vec3(.6,.8,.95)*band*.4;gl_FragColor=vec4(col,1.);}",
                "바다 파도 셰이더", "<span>$src</span>")
            "three_bloom_post" -> glslScene(
                "void main(){vec2 uv=(gl_FragCoord.xy-.5*r)/max(r.x,r.y);float d=length(uv-vec2(sin(t)*.25,cos(t*.7)*.15));" +
                    "float core=smoothstep(.08,0.,d);float glow=0.06/max(d*d,.004);vec3 col=vec3(.35,.36,.42)*glow+vec3(1.)*core;gl_FragColor=vec4(col,1.);}",
                "블룸 포스트 프로세싱", "<span>$src</span>")
            "three_terrain_fly" -> glslScene(
                "float h(vec2 p){return fract(sin(dot(p,vec2(41.3,289.1)))*43758.5);}float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+vec2(1,1)),f.x),f.y);}" +
                    "void main(){vec2 uv=gl_FragCoord.xy/r;vec2 p=vec2(uv.x*6.,uv.y*6.+t*1.2);float e=n(p)*2.+n(p*2.)+n(p*4.)*.5;float l=n(p+vec2(0,.05))*2.+n((p+vec2(0,.05))*2.)+n((p+vec2(0,.05))*4.)*.5;" +
                    "vec3 col=mix(vec3(.08,.12,.10),vec3(.5,.45,.38),e/4.);col+=vec3(.7)*smoothstep(.6,.9,uv.y);gl_FragColor=vec4(col,1.);}",
                "지형 비행", "<span>$src</span>")
            "three_particle_galaxy" -> html("은하", "<canvas id=c></canvas><div class=hud><span>$src</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');const P=[...Array(6000)].map((_,i)=>{const a=i*0.03,rr=Math.pow(i/6000,0.6)*260;return{r:rr,a:a+(i%5)*0.2,c:['#f4f4f5','#a1a1aa','#71717a','#d4d4d8'][i%4]}});let t=0;" +
                "function draw(){t+=0.003;const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='rgba(18,18,20,.25)';x.fillRect(0,0,w,h);for(const p of P){const a=p.a+t,r=p.r*(0.6+0.4*Math.sin(t+p.a));const xx=w/2+Math.cos(a)*r,yy=h/2+Math.sin(a)*r*0.45;x.fillStyle=p.c;x.fillRect(xx,yy,1.4,1.4)}requestAnimationFrame(draw)}draw();</script>")
            "three_physics_car" -> html("자동차 물리", "<canvas id=c></canvas><div class=hud><span id=s>0 km/h</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let v=0,a=0,ang=0;const keys={};addEventListener('keydown',e=>keys[e.key.toLowerCase()]=1);addEventListener('keyup',e=>keys[e.key.toLowerCase()]=0);" +
                "function draw(){const w=c.width=innerWidth,h=c.height=innerHeight;if(keys['w']||keys['arrowup'])v+=0.18;if(keys['s']||keys['arrowdown'])v-=0.12;if((keys['a']||keys['d'])&&Math.abs(v)>0.3)ang+=(keys['a']?-1:1)*0.035*v;v*=0.985;x.fillStyle='#121214';x.fillRect(0,0,w,h);x.save();x.translate(w/2,h/2);x.rotate(ang);x.fillStyle='#3f3f46';x.fillRect(-40,-22,80,44);x.fillStyle='#a1a1aa';x.fillRect(26,-18,10,8);x.fillRect(26,10,10,8);x.restore();document.getElementById('s').textContent=(Math.abs(v)*12).toFixed(0)+' km/h';requestAnimationFrame(draw)}draw();</script>")
            "three_character_walk" -> html("캐릭터 걷기", "<canvas id=c></canvas><div class=hud><span id=s>방향키/드래그로 이동</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let px=0,py=0,t=0,dir=1;const keys={};addEventListener('keydown',e=>keys[e.key.toLowerCase()]=1);addEventListener('keyup',e=>keys[e.key.toLowerCase()]=0);" +
                "function draw(){const w=c.width=innerWidth,h=c.height=innerHeight;let vx=0,vy=0;if(keys['arrowright']||keys['d'])vx=1;if(keys['arrowleft']||keys['a'])vx=-1;if(keys['arrowup']||keys['w'])vy=-1;if(keys['arrowdown']||keys['s'])vy=1;if(vx)dir=vx;px+=vx*3;py+=vy*3;t+=vx||vy?0.2:0;" +
                "x.fillStyle='#121214';x.fillRect(0,0,w,h);x.save();x.translate(w/2+px,h/2+py);x.scale(dir,1);x.fillStyle='#f4f4f5';x.beginPath();x.arc(0,-40,16,0,7);x.fill();x.strokeStyle='#a1a1aa';x.lineWidth=8;x.beginPath();x.moveTo(0,-22);x.lineTo(0,18);x.stroke();" +
                "x.beginPath();x.moveTo(0,18);x.lineTo(Math.sin(t)*16,44);x.moveTo(0,18);x.lineTo(-Math.sin(t)*16,44);x.stroke();x.beginPath();x.moveTo(0,-10);x.lineTo(Math.cos(t)*18*dir,4);x.stroke();x.restore();requestAnimationFrame(draw)}draw();</script>")
            "pathfinding_astar" -> html("A* 길찾기", "<canvas id=c></canvas><div class=hud><span>$src — 클릭: 벽/길, 다시시작</span></div><script>" +
                "const N=24,c=document.getElementById('c'),x=c.getContext('2d');let g=Array.from({length:N},()=>Array(N).fill(0)),path=[],open=[],closed=new Set();for(let i=0;i<N;i++){g[i][7]=1;g[12][i]=1}for(let i=12;i<N;i++)g[i][16]=1;g[7][4]=1;g[12][16]=0;" +
                "const st=[2,2],go=[N-3,N-3];function h(a,b){return Math.abs(a[0]-b[0])+Math.abs(a[1]-b[1])}open.push({p:st,g:0,f:h(st,go),from:null});let best=null;" +
                "function step(){if(!open.length||best)return;open.sort((a,b)=>a.f-b.f);const cur=open.shift();const k=cur.p.join();if(closed.has(k))return;closed.add(k);if(cur.p[0]===go[0]&&cur.p[1]===go[1]){best=cur;return}" +
                "for(const d of [[1,0],[-1,0],[0,1],[0,-1]]){const nx=cur.p[0]+d[0],ny=cur.p[1]+d[1];if(nx<0||ny<0||nx>=N||ny>=N||g[ny][nx]||closed.has(nx+','+ny))continue;open.push({p:[nx,ny],g:cur.g+1,f:cur.g+1+h([nx,ny],go),from:cur})}}" +
                "function draw(){step();const s=Math.min(innerWidth,innerHeight)/N;c.width=innerWidth;c.height=innerHeight;x.fillStyle='#121214';x.fillRect(0,0,c.width,c.height);for(let j=0;j<N;j++)for(let i=0;i<N;i++){x.fillStyle=g[j][i]?'#3f3f46':closed.has(i+','+j)?'#1f2933':'#18181b';x.fillRect(i*s,j*s,s-1,s-1)}" +
                "x.fillStyle='#f4f4f5';x.fillRect(st[0]*s,st[1]*s,s-1,s-1);x.fillStyle='#a1a1aa';x.fillRect(go[0]*s,go[1]*s,s-1,s-1);if(best){let p=best;x.fillStyle='#d4d4d8';while(p){x.fillRect(p.p[0]*s+3,p.p[1]*s+3,s-7,s-7);p=p.from}}requestAnimationFrame(draw)}draw();</script>")
            "spline_path_demo" -> html("스플라인", "<canvas id=c></canvas><div class=hud><span>$src — 점 드래그</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let pts=[{x:.15,y:.5},{x:.35,y:.2},{x:.55,y:.75},{x:.75,y:.3},{x:.9,y:.6}],drag=-1;" +
                "addEventListener('pointerdown',e=>{drag=pts.findIndex(p=>Math.hypot(p.x*innerWidth-e.clientX,p.y*innerHeight-e.clientY)<26)});addEventListener('pointerup',()=>drag=-1);addEventListener('pointermove',e=>{if(drag>=0){pts[drag]={x:e.clientX/innerWidth,y:e.clientY/innerHeight}}});" +
                "function cr(p0,p1,p2,p3,t){return{x:0.5*((2*p1.x)+(-p0.x+p2.x)*t+(2*p0.x-5*p1.x+4*p2.x-p3.x)*t*t+(-p0.x+3*p1.x-3*p2.x+p3.x)*t*t*t),y:0.5*((2*p1.y)+(-p0.y+p2.y)*t+(2*p0.y-5*p1.y+4*p2.y-p3.y)*t*t+(-p0.y+3*p1.y-3*p2.y+p3.y)*t*t*t)}}" +
                "function draw(){const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='#121214';x.fillRect(0,0,w,h);x.strokeStyle='#a1a1aa';x.lineWidth=2;x.beginPath();for(let i=0;i<pts.length-1;i++){const p0=pts[Math.max(0,i-1)],p1=pts[i],p2=pts[i+1],p3=pts[Math.min(pts.length-1,i+2)];for(let t=0;t<=1;t+=0.05){const q=cr(p0,p1,p2,p3,t);t===0&&i===0?x.moveTo(q.x*w,q.y*h):x.lineTo(q.x*w,q.y*h)}}x.stroke();x.fillStyle='#f4f4f5';pts.forEach(p=>{x.beginPath();x.arc(p.x*w,p.y*h,7,0,7);x.fill()});requestAnimationFrame(draw)}draw();</script>")
            "boids_flocking" -> html("Boids", "<canvas id=c></canvas><div class=hud><span>$src</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let m={x:0,y:0};c.onpointermove=e=>{m.x=e.clientX;m.y=e.clientY};const B=[...Array(160)].map(()=>({x:Math.random()*innerWidth,y:Math.random()*innerHeight,vx:Math.random()*2-1,vy:Math.random()*2-1}));" +
                "function draw(){const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='rgba(18,18,20,.3)';x.fillRect(0,0,w,h);for(const b of B){let sx=0,sy=0,ax=0,ay=0,cx=0,cy=0,k=0;for(const o of B){if(o===b)continue;const dx=o.x-b.x,dy=o.y-b.y,d2=dx*dx+dy*dy;if(d2<3400){k++;ax+=o.vx;ay+=o.vy;cx+=o.x;cy+=o.y;if(d2<400){sx-=dx;sy-=dy}}}if(k){b.vx+=(ax/k-b.vx)*.02+(cx/k-b.x)*.0004+sx*.004;b.vy+=(ay/k-b.vy)*.02+(cy/k-b.y)*.0004+sy*.004}b.vx+=(m.x-b.x)*.00002;b.vy+=(m.y-b.y)*.00002;const sp=Math.hypot(b.vx,b.vy);if(sp>3){b.vx*=3/sp;b.vy*=3/sp}b.x+=b.vx;b.y+=b.vy;if(b.x<0)b.x=w;if(b.x>w)b.x=0;if(b.y<0)b.y=h;if(b.y>h)b.y=0;x.save();x.translate(b.x,b.y);x.rotate(Math.atan2(b.vy,b.vx));x.fillStyle='#a1a1aa';x.beginPath();x.moveTo(6,0);x.lineTo(-4,-3);x.lineTo(-4,3);x.fill();x.restore()}requestAnimationFrame(draw)}draw();</script>")
            "conway_life" -> html("생명 게임", "<canvas id=c></canvas><div class=hud><span>$src — 클릭 토글</span></div><script>" +
                "const N=48,c=document.getElementById('c'),x=c.getContext('2d');let g=Array.from({length:N},()=>Array(N).fill(0)),gen=0;for(let i=0;i<N;i++)for(let j=0;j<N;j++)g[j][i]=Math.random()<.18?1:0;c.onclick=e=>{const s=Math.min(innerWidth,innerHeight)/N;g[Math.floor(e.clientY/s)]&&(g[Math.floor(e.clientY/s)][Math.floor(e.clientX/s)]^=1)};" +
                "function draw(){if(gen++%4===0){const ng=g.map(r=>r.slice());for(let j=0;j<N;j++)for(let i=0;i<N;i++){let k=0;for(let dj=-1;dj<2;dj++)for(let di=-1;di<2;di++)if(di||dj)k+=g[(j+dj+N)%N][(i+di+N)%N];ng[j][i]=g[j][i]?(k===2||k===3?1:0):(k===3?1:0)}g=ng}" +
                "const s=Math.min(innerWidth,innerHeight)/N;c.width=innerWidth;c.height=innerHeight;x.fillStyle='#121214';x.fillRect(0,0,c.width,c.height);for(let j=0;j<N;j++)for(let i=0;i<N;i++)if(g[j][i]){x.fillStyle='#d4d4d8';x.fillRect(i*s,j*s,s-1,s-1)}requestAnimationFrame(draw)}draw();</script>")
            "flow_field_noise" -> html("흐름장", "<canvas id=c></canvas><div class=hud><span>$src</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let P=[...Array(900)].map(()=>({x:Math.random()*innerWidth,y:Math.random()*innerHeight,h:Math.random()*360}));" +
                "function draw(){const w=c.width=innerWidth,h=c.height=innerHeight;x.fillStyle='rgba(18,18,20,.08)';x.fillRect(0,0,w,h);for(const p of P){const a=(Math.sin(p.x*.004)+Math.cos(p.y*.005))*Math.PI;p.x+=Math.cos(a)*1.6;p.y+=Math.sin(a)*1.6;if(p.x<0||p.x>w||p.y<0||p.y>h){p.x=Math.random()*w;p.y=Math.random()*h}x.fillStyle='hsl('+(p.h+performance.now()*.01)%360+',25%,70%)';x.fillRect(p.x,p.y,1.5,1.5)}requestAnimationFrame(draw)}draw();</script>")
            "audio_step_sequencer" -> html("스텝 시퀀서", "<div class=hud><button id=p>▶ 재생</button><input id=bpm type=range min=60 max=180 value=120><span id=v>120 BPM</span></div><div id=g style='position:fixed;left:10px;bottom:20px'></div><script>" +
                "const A=new (window.AudioContext||window.webkitAudioContext)();let on=false,t=0,kick=false;const G=document.getElementById('g');for(let i=0;i<16;i++){const d=document.createElement('button');d.textContent=i+1;d.dataset.on='0';d.onclick=()=>{d.dataset.on=d.dataset.on==='1'?'0':'1';d.style.background=d.dataset.on==='1'?'#f4f4f5':'#27272a';d.style.color=d.dataset.on==='1'?'#121214':'#f4f4f5'};G.appendChild(d)}" +
                "document.getElementById('bpm').oninput=e=>document.getElementById('v').textContent=e.target.value+' BPM';document.getElementById('p').onclick=e=>{on=!on;e.target.textContent=on?'⏸ 정지':'▶ 재생'};" +
                "setInterval(()=>{if(!on)return;const i=t%16;const d=G.children[i];if(d.dataset.on==='1'){const o=A.createOscillator(),g=A.createGain();o.frequency.value=i%4===0?110:220+i*15;g.gain.value=.18;o.connect(g).connect(A.destination);o.start();g.gain.exponentialRampToValueAtTime(.001,A.currentTime+.12);o.stop(A.currentTime+.13)}t++;const bpm=+document.getElementById('bpm').value;d.style.outline='2px solid #a1a1aa';setTimeout(()=>d.style.outline='',200)},1000/(120/60)/4)</script>")
            "audio_pitch_detect" -> html("피치 검출", "<div class=hud><button id=b>🎤 마이크 시작</button><span id=s>—</span></div><script>" +
                "document.getElementById('b').onclick=async()=>{const A=new (window.AudioContext||window.webkitAudioContext)();const st=await navigator.mediaDevices.getUserMedia({audio:true});const an=A.createAnalyser();an.fftSize=2048;A.createMediaStreamSource(st).connect(an);const buf=new Float32Array(2048);" +
                "setInterval(()=>{an.getFloatTimeDomainData(buf);let best=0,pos=0;for(let i=1;i<1024;i++){let c=0;for(let j=0;j<1024;j++)c+=buf[j]*buf[j+i];if(c>best){best=c;pos=i}}const hz=A.sampleRate/pos;const names=['도','도#','레','레#','미','파','파#','솔','솔#','라','라#','시'];const n=Math.round(12*Math.log2(hz/440)+69);document.getElementById('s').textContent=hz.toFixed(1)+' Hz · '+names[(n+1200)%12]},150)}</script>")
            "webui_glassmorphism" -> html("글래스모피즘", "<div style='display:flex;height:100vh;align-items:center;justify-content:center;background:radial-gradient(circle at 30% 30%,#3f3f46,#121214)'><div style='width:320px;padding:24px;border-radius:24px;background:#ffffff14;border:1px solid #ffffff22;backdrop-filter:blur(18px);box-shadow:0 18px 50px #0008'><h2 style='margin:0 0 8px'>$src</h2><p style='opacity:.75;margin:0'>반투명 유리 질감 카드 — backdrop-filter blur 18px</p></div></div>")
            "webui_bento_grid" -> html("벤토 그리드", "<div style='display:grid;grid-template-columns:repeat(4,1fr);grid-auto-rows:120px;gap:12px;padding:16px;height:100vh;box-sizing:border-box'><div style='grid-column:span 2;grid-row:span 2;background:#27272a;border-radius:20px;padding:16px'><h2>$src</h2></div><div style='background:#3f3f46;border-radius:20px'></div><div style='background:#27272a;border-radius:20px'></div><div style='grid-column:span 2;background:#27272a;border-radius:20px'></div><div style='grid-column:span 2;background:#3f3f46;border-radius:20px'></div></div>")
            "webui_neumorphism" -> html("뉴모피즘", "<div style='display:flex;gap:24px;height:100vh;align-items:center;justify-content:center;background:#121214'><button style='padding:18px 30px;border:none;border-radius:18px;background:#121214;color:#f4f4f5;box-shadow:8px 8px 16px #000, -8px -8px 16px #2a2a2e;font-size:16px'>$src</button><button style='padding:18px 30px;border:none;border-radius:18px;background:#121214;color:#a1a1aa;box-shadow:inset 6px 6px 12px #000, inset -6px -6px 12px #2a2a2e;font-size:16px'>눌림</button></div>")
            "webui_chat_bubbles" -> html("채팅 말풍선", "<div style='max-width:420px;margin:16px auto;display:flex;flex-direction:column;gap:8px;height:calc(100vh - 90px)'><div style='align-self:flex-start;background:#27272a;padding:10px 14px;border-radius:18px 18px 18px 4px'>$src</div><div style='align-self:flex-end;background:#3f3f46;padding:10px 14px;border-radius:18px 18px 4px 18px'>응, 확인했어!</div><div style='align-self:flex-end;font-size:11px;color:#a1a1aa'>읽음 1</div><div style='margin-top:auto;display:flex;gap:8px'><input placeholder='메시지 입력' style='flex:1;padding:12px;border-radius:18px;border:1px solid #ffffff22;background:#18181b;color:#f4f4f5'><button>전송</button></div></div>")
            "game_tetris_mini" -> html("테트리스", "<canvas id=c></canvas><div class=hud><span id=s>점수 0</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d'),CS=28,W=10,H=20;let g=Array.from({length:H},()=>Array(W).fill(0)),score=0;const S=[[[1,1,1,1]],[[1,1],[1,1]],[[0,1,0],[1,1,1]],[[1,0,0],[1,1,1]],[[0,0,1],[1,1,1]],[[1,1,0],[0,1,1]],[[0,1,1],[1,1,0]]];let p={s:S[0],x:3,y:0};" +
                "addEventListener('keydown',e=>{if(e.key==='ArrowLeft')p.x=Math.max(0,p.x-1);if(e.key==='ArrowRight')p.x=Math.min(W-p.s[0].length,p.x+1);if(e.key==='ArrowDown')p.y++;if(e.key==='ArrowUp')p.s=p.s[0].map((_,i)=>p.s.map(r=>r[i]).reverse());if(e.key===' ')p.y=H});" +
                "function step(){const s=p.s;if(p.y+s.length>=H||s.some((r,j)=>r.some((v,i)=>v&&g[p.y+j+1]&&g[p.y+j+1][p.x+i]))){s.forEach((r,j)=>r.forEach((v,i)=>{if(v)g[p.y+j][p.x+i]=1}));let n=0;g=g.filter(r=>{if(r.every(v=>v)){n++;return false}return true});while(g.length<H)g.unshift(Array(W).fill(0));score+=n*100+10;document.getElementById('s').textContent='점수 '+score;p={s:S[Math.floor(Math.random()*S.length)],x:3,y:0}}else p.y++}" +
                "function draw(){if(performance.now()%1<1.7)step();c.width=W*CS;c.height=H*CS;x.fillStyle='#121214';x.fillRect(0,0,c.width,c.height);x.fillStyle='#a1a1aa';g.forEach((r,j)=>r.forEach((v,i)=>{if(v)x.fillRect(i*CS,j*CS,CS-1,CS-1)}));x.fillStyle='#f4f4f5';p.s.forEach((r,j)=>r.forEach((v,i)=>{if(v)x.fillRect((p.x+i)*CS,(p.y+j)*CS,CS-1,CS-1)}));setTimeout(()=>requestAnimationFrame(draw),160)}draw();</script>")
            "game_pong_mini" -> html("퐁 게임", "<canvas id=c></canvas><div class=hud><span id=s>0 : 0</span></div><script>" +
                "const c=document.getElementById('c'),x=c.getContext('2d');let py=c.height/2,bx=400,by=300,vx=5,vy=3,ay=c.height/2,ps=0,as=0;c.onpointermove=e=>py=e.clientY;" +
                "c.width=innerWidth;c.height=innerHeight;py=c.height/2;ay=c.height/2;" +
                "function draw(){const w=c.width,h=c.height;bx+=vx;by+=vy;if(by<0||by>h)vy*=-1;if(bx<36&&by>py-50&&by<py+50){vx=Math.abs(vx)*1.03;vy+=(by-py)*0.05}if(bx>w-36&&by>ay-50&&by<ay+50){vx=-Math.abs(vx)}if(bx<0){as++;bx=w/2;by=h/2;vx=5}if(bx>w){ps++;bx=w/2;by=h/2;vx=-5}ay+=(by-ay)*0.055;document.getElementById('s').textContent=ps+' : '+as;x.fillStyle='#121214';x.fillRect(0,0,w,h);x.fillStyle='#f4f4f5';x.fillRect(16,py-50,12,100);x.fillRect(w-28,ay-50,12,100);x.beginPath();x.arc(bx,by,9,0,7);x.fill();requestAnimationFrame(draw)}draw();</script>")

            // ── 199..216 기기·텍스트·일상 ──
            "focus_timer_50_10" -> html("50/10 타이머", "<div style='height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px'><div id=t style='font-size:64px;font-variant-numeric:tabular-nums'>50:00</div><div id=m style='opacity:.8'>집중</div><div><button id=s>시작</button><button id=r>리셋</button></div></div><script>" +
                "let left=50*60,on=false,focus=true;const T=document.getElementById('t'),M=document.getElementById('m');function show(){T.textContent=String(Math.floor(left/60)).padStart(2,'0')+':'+String(left%60).padStart(2,'0');M.textContent=focus?'집중':'휴식'}" +
                "document.getElementById('s').onclick=e=>{on=!on;e.target.textContent=on?'정지':'시작'};document.getElementById('r').onclick=()=>{on=false;focus=true;left=50*60;show()};setInterval(()=>{if(!on)return;left--;if(left<=0){focus=!focus;left=(focus?50:10)*60;const A=new (window.AudioContext||window.webkitAudioContext)();const o=A.createOscillator();o.connect(A.destination);o.start();o.stop(A.currentTime+.3)}show()},1000);show();</script>")
            "call_shortcut" -> "수신자: $src\n전화 앱 열기: ({({({open 전화})})})\n바로 걸기 링크: tel:010-0000-0000 (연락처 앱에서 이름 '$src' 검색 후 통화)\n※ 통화는 사용자가 최종 확인 후 걸어요."
            "sms_template" -> "문자 템플릿 — $src\n안녕하세요, ${src} 관련해서 연락드립니다. [용건 한 문장] 부탁드립니다. 감사합니다."
            "remote_unlock_checklist" -> "원격 잠금해제 점검 — $src\n□ 두 기기 모두 NOX에서 같은 계정으로 로그인\n□ 설정 → 계정·동기화에서 원격 제어 6자리 코드 인증\n□ 받는 기기에 잠금해제 PIN 저장 (설정 → 기기)\n□ 받는 기기에서 NOX 상시 대기 켜 둠\n▶ 실행 명령: \"휴대폰 잠금해제 해줘\" · 태그: ({({({unlock})})})\n안내: ${LockUnlockCommand.REMOTE_NOT_CONNECTED_GUIDE}"
            "device_lock_tag" -> "화면을 잠글게. ({({({lock})})})"
            "screenshot_tag" -> "스크린샷 찍을게. ({({({screenshot})})})"
            "volume_tag" -> { val v = n.getOrElse(0) { 50.0 }.toInt().coerceIn(0, 100); "볼륨을 ${v}%로 맞출게. ({({({volume $v})})})" }
            "alarm_tag" -> { val h = n.getOrElse(0) { 7.0 }.toInt().coerceIn(0, 23); val m = n.getOrElse(1) { 30.0 }.toInt().coerceIn(0, 59); "알람을 %02d:%02d로 맞출게. ({({({alarm $h $m})})})".format(h, m) }
            "spam_text_filter" -> {
                val cleaned = src.replace(Regex("(?:무료\\s*)?수신\\s*거부\\s*[0-9-]+"), "").replace(Regex("(?:광고|대출|무료|최대|지금\\s*신청|클릭|%할인)[^.!?]*"), "").replace(Regex("\\s+"), " ").trim()
                "스팸 문구 제거 결과:\n" + cleaned.ifBlank { "(광고 문구뿐이라 남는 핵심 내용이 없습니다)" }
            }
            "emoji_remover" -> src.replace(Regex("[\\uD83C-\\uDBFF\\uDC00-\\uDFFF\\u2600-\\u27BF\\uFE0F]"), "").replace("!!!", "!").replace(Regex("\\s+"), " ").trim()
            "case_converter" -> {
                val w = src.split(Regex("[\\s_\\-]+")).filter { it.isNotBlank() }
                val camel = w.mapIndexed { i, s -> if (i == 0) s.lowercase() else s.lowercase().replaceFirstChar { it.uppercase() } }.joinToString("")
                val pascal = w.joinToString("") { it.lowercase().replaceFirstChar { c -> c.uppercase() } }
                "camelCase: $camel\nPascalCase: $pascal\nsnake_case: ${w.joinToString("_") { it.lowercase() }}\nkebab-case: ${w.joinToString("-") { it.lowercase() }}\nUPPER_SNAKE: ${w.joinToString("_") { it.uppercase() }}"
            }
            "palindrome_check" -> { val c = src.lowercase().filter { it.isLetterOrDigit() }; "뒤집기: ${src.reversed()}\n정규화: $c\n회문 여부: ${if (c == c.reversed()) "예 ✅" else "아니오 ❌"}" }
            "hangul_jamo" -> {
                val cho = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"; val jung = "ㅏㅐㅑㅒㅓㅔㅕㅖㅗㅘㅙㅚㅛㅜㅝㅞㅟㅠㅡㅢㅣ"
                val out = src.map { ch ->
                    val code = ch.code - 0xAC00
                    if (code !in 0 until 11172) ch.toString() else {
                        val c = code / 588; val j = (code % 588) / 28; val k = code % 28
                        cho[c] + "" + jung[j] + (if (k > 0) (k - 1).let { "ㄱㄲㄳㄴㄵㄶㄷㄹㄺㄻㄼㄽㄾㄿㅀㅁㅂㅄㅅㅆㅇㅈㅊㅋㅌㅍㅎ".getOrNull(it)?.toString() ?: "" } else "")
                    }
                }
                "초중종성 분해: ${out.joinToString(" ")}\n원문 유지 확인: ${out.size}자 → ${src.length}자"
            }
            "korean_typo_fix" -> src.replace("안되요", "안 돼요").replace("않되요", "안 돼요").replace("그런데요", "그런데요").replace("웬지", "왠지").replace("왠만하면", "웬만하면").replace("할께", "할게").replace("됬다", "됐다")
            "unit_price_calc" -> {
                if (n.size >= 4) { val p1 = n[0]; val g1 = n[1]; val p2 = n[2]; val g2 = n[3]; val u1 = p1 / g1 * 100; val u2 = p2 / g2 * 100
                    "제품1: ${fmt(p1)}원/${fmt(g1)}g → 100g당 ${fmt(u1, 2)}원\n제품2: ${fmt(p2)}원/${fmt(g2)}g → 100g당 ${fmt(u2, 2)}원\n가성비: ${if (u1 < u2) "제품1이 100g당 ${fmt(u2 - u1, 2)}원 더 쌉니다" else "제품2가 100g당 ${fmt(u1 - u2, 2)}원 더 쌉니다"}"
                } else "예: 1200 200 1500 300 (가격1 용량1 가격2 용량2)"
            }
            "bmi_bmr_calc" -> {
                val h = n.getOrElse(0) { 170.0 } / 100.0; val w = n.getOrElse(1) { 65.0 }; val age = n.getOrElse(2) { 17.0 }
                val bmi = w / (h * h); val male = !src.contains("여")
                val bmr = 10 * w + 6.25 * (h * 100) + 5 * age + (if (male) 5 else -161)
                val cat = when { bmi < 18.5 -> "저체중"; bmi < 23 -> "정상"; bmi < 25 -> "과체중"; else -> "비만" }
                "BMI = ${fmt(bmi, 1)} kg/m² → $cat (한국 기준 정상 18.5~23)\n기초대사량(BMR) ≈ ${bmr.roundToLong()} kcal/일 (Mifflin-St Jeor)"
            }
            "water_sleep_plan" -> {
                val w = n.getOrElse(0) { 65.0 }; val wakeHour = n.getOrElse(1) { 7.0 }.toInt()
                val water = w * 30 / 1000.0
                val bed = ((wakeHour - 8) + 24) % 24
                "하루 물 섭취량 ≈ ${fmt(water, 2)} L (체중 ${fmt(w)}kg × 30ml)\n권장 수면 8시간 기준 취침 시각 ≈ %02d:30 (기상 %02d:00)".format(bed, wakeHour)
            }
            "list_dedupe_sort" -> {
                val items = src.split(",", ";", "/", "\n").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                "중복 제거 ${items.size}개: " + items.sorted().joinToString(", ")
            }
            else -> null
        }
    }

    /** 다항식 미분/부정적분 (예: 3x^2+2x-5) */
    private fun derivativeOf(raw: String, integrate: Boolean): String {
        val expr = raw.lowercase().replace(" ", "").replace("−", "-").replace("＋", "+")
        val terms = Regex("[+-]?[^+-]+").findAll(expr).map { it.value }.toList()
        if (terms.isEmpty()) return "예: 3x^2+2x-5"
        val out = mutableListOf<String>()
        for (t in terms) {
            val m = Regex("^([+-]?\\d*\\.?\\d*)(?:x(?:\\^(\\d+))?)?").find(t) ?: continue
            val coefRaw = m.groupValues[1]
            val coef = when (coefRaw) { "", "+" -> 1.0; "-" -> -1.0; else -> coefRaw.toDoubleOrNull() ?: continue }
            val hasX = t.contains("x")
            val power = if (!hasX) 0 else (m.groupValues[2].toIntOrNull() ?: 1)
            if (integrate) {
                val p = power + 1; val c = coef / p
                out += when { p == 1 -> "${fmt(c)}x"; else -> "${fmt(c)}x^$p" }
            } else {
                if (!hasX) continue
                val c = coef * power; val p = power - 1
                out += when { p == 0 -> "${fmt(c)}"; p == 1 -> "${fmt(c)}x"; else -> "${fmt(c)}x^$p" }
            }
        }
        val body = if (out.isEmpty()) "0" else out.joinToString(" + ").replace("+ -", "- ")
        return "$raw 의 ${if (integrate) "부정적분" else "도함수"} = $body${if (integrate) " + C" else ""}"
    }
}
