package com.nexus.agent.ui

/**
 * 1.0.81 — 설정창 정리: 한 화면에 쏟아지던 수십 개 카드를 6개 대분류로 접고 펼치며(기본은 접힘 · 핵심 1개만 열림),
 * 상단 검색·필터로 원하는 항목을 바로 찾게 한다. (순수 Kotlin · 단위 테스트 대상)
 */
data class SettingsGroup(
    val id: String,
    val title: String,
    val summary: String,
    /** 검색에 걸리는 키워드 (공백으로 구분) */
    val keywords: String,
    /** 접힌 상태에서 보여 줄 카드 수 */
    val count: Int,
    /** 처음부터 펼쳐 둘 핵심 그룹인지 */
    val defaultOpen: Boolean = false,
)

object SettingsGroups {

    val BASIC = SettingsGroup(
        id = "basic",
        title = "기본 · 화면 · 동작",
        summary = "에이전트 이름 · 글씨 크기 · 성격·말투 · 작업 방식",
        keywords = "에이전트 이름 글씨 크기 폰트 성격 말투 캐릭터 비전 스크린샷 플로팅 패널 돌아오기 혼잣말 프롬프트 보조 새 대화 첫 반응 첫 톡 2단 응답",
        count = 4,
        defaultOpen = true,
    )
    val VOICE = SettingsGroup(
        id = "voice",
        title = "음성 · 통화 · TTS",
        summary = "음성 안내 · 연속 통화 · 기기 목소리 · 오프라인 신경망 TTS",
        keywords = "음성 안내 연속 대화 통화 속도 기기 기본 목소리 오프라인 신경망 Supertonic 화자",
        count = 3,
    )
    val SECURITY = SettingsGroup(
        id = "security",
        title = "얼굴인식 · 보안 · 시선 마우스 · 손 제스처",
        summary = "앱 잠금(생체인증) · 자체 얼굴 학습 · 잠금 감도 · 시선 마우스(응시 클릭 기본) · 공중 손 제스처(에어 마우스)",
        keywords = "앱 잠금 얼굴 인식 생체 인증 지문 잠금 해제 자체 얼굴 학습 감도 보안 시선 마우스 눈동자 홍채 깜박임 더블블링크 커서 보정 카메라 센서 5점 응시 클릭 머무름 입 벌리기 정면 영점 공중 손 제스처 에어 마우스 핀치 집기 스크롤 주먹",
        count = 2,
    )
    val WAKE = SettingsGroup(
        id = "wake",
        title = "호출어 · 상시 마이크",
        summary = "상시 대기 · 호출어 '헤이 녹스' · 감도 · 음성인식 맥락 교정 · 자동 보정",
        keywords = "호출어 헤이 녹스 녹스야 상시 마이크 대기 감도 dB 자동 감도 음성인식 맥락 교정 자동 보정 목소리 학습 내 목소리 등록",
        count = 1,
    )
    val VOICE_API = SettingsGroup(
        id = "voice_api",
        title = "음성 API 키",
        summary = "ElevenLabs · Typecast · Fish Audio (선택)",
        keywords = "elevenlabs typecast fish audio api 키 음성 목소리",
        count = 3,
    )
    /** 1.0.86 — AI · 연동: GitHub 전권 에이전트(코드 수정·커밋·빌드) 토큰 */
    val INTEGRATION = SettingsGroup(
        id = "integration",
        title = "AI · 연동",
        summary = "GitHub 연동 (코드 수정 · 커밋 · 빌드) · 토큰 연결 상태 테스트",
        keywords = "github 깃허브 토큰 연동 코드 수정 커밋 빌드 레포 저장소 액션 actions 워크플로 연동",
        count = 1,
    )
    val INFO = SettingsGroup(
        id = "info",
        title = "진단 · 정보",
        summary = "버전 정보 · 문제해결 · 크래시 로그",
        keywords = "정보 버전 문제해결 크래시 로그 오류 진단",
        count = 2,
    )

    val ALL: List<SettingsGroup> = listOf(BASIC, VOICE, SECURITY, WAKE, VOICE_API, INTEGRATION, INFO)

    /** 검색어·필터 칩으로 보여 줄 그룹 id 목록. 필터가 "all" 이고 검색어가 비면 전체 */
    fun visibleIds(filter: String, query: String): Set<String> {
        val q = query.trim().lowercase()
        return ALL.filter { g ->
            val filterOk = filter == "all" || filter == g.id
            val queryOk = q.isEmpty() ||
                g.title.lowercase().contains(q) || g.summary.lowercase().contains(q) || g.keywords.lowercase().contains(q)
            filterOk && queryOk
        }.map { it.id }.toSet()
    }

    fun isVisible(visibleIds: Set<String>, id: String): Boolean = id in visibleIds

    /** 검색 중이면 맞는 그룹을 자동으로 펼쳐 결과를 바로 보여 준다 */
    fun autoOpenOnSearch(current: Set<String>, query: String, filter: String): Set<String> {
        val q = query.trim()
        if (q.isEmpty() && filter == "all") return current
        val ids = visibleIds(filter, q)
        return if (ids.isEmpty()) current else current + ids
    }

    fun defaultOpen(): Set<String> = ALL.filter { it.defaultOpen }.map { it.id }.toSet()

    fun summaryOf(id: String): String = ALL.firstOrNull { it.id == id }?.title ?: id
}
