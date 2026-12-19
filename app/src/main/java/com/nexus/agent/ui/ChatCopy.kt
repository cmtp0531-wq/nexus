package com.nexus.agent.ui

/** 빈 채팅 화면에 보여 줄 실전 제안 한 줄 (모노크롬 벡터 아이콘 + 글자만) */
data class ChatSuggestion(val text: String, val glyph: Glyph)

/** 1.0.22 — 시간대별 짧은 인사 (빈 화면) */
fun greetingForHour(hour: Int): String = when (hour) {
    in 5..11 -> "좋은 아침이야, 뭐 도와줄까?"
    in 12..17 -> "좋은 오후야, 뭐 도와줄까?"
    in 18..23 -> "좋은 저녁이야, 뭐 도와줄까?"
    else -> "좋은 밤이야, 뭐 도와줄까?"
}

val chatSuggestions: List<ChatSuggestion> = listOf(
    ChatSuggestion("웹에서 최신 AI 뉴스 찾아줘", Glyph.SEARCH),
    ChatSuggestion("미니 게임 HTML로 짜줘", Glyph.CODE),
    ChatSuggestion("폰에서 유튜브 틀어줘", Glyph.REMOTE),
    ChatSuggestion("오늘 일정 알려줘", Glyph.CLOCK),
)
