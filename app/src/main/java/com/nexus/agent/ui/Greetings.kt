package com.nexus.agent.ui

import java.util.Random

/**
 * 1.0.38 — 노션/클로드 스타일 빈 채팅 화면에 띄우는 NOX 로고 + 시간대별 무작위 인사말 100여 가지.
 *
 * 시간 구간
 *  - 늦은 밤/새벽 : 22:00 ~ 04:59 (lateNight, 22개)
 *  - 아침         : 05:00 ~ 11:59 (morning, 26개)
 *  - 점심/낮      : 12:00 ~ 16:59 (day, 26개)
 *  - 저녁         : 17:00 ~ 21:59 (evening, 30개)
 * 합계 104개. Android 의존성이 없는 순수 Kotlin 이라 단위 테스트로 그대로 검증한다.
 */
object Greetings {

    /** 빈 화면 인사말이 타자 치듯 나타나는 간격(ms) — ~38자/초 */
    const val TYPEWRITER_INTERVAL_MS = 26L
    /** AI 답변 타이핑 모션 — 분당 약 2,000타 (33자/초 · 30ms 간격) */
    const val REPLY_CHARS_PER_MINUTE = 2000
    const val REPLY_TYPING_INTERVAL_MS = 30L
    /** 방금 생성된 답변으로 볼 최신 시간 창(ms) — 히스토리를 다시 열면 타자 모션을 돌리지 않는다 */
    const val FRESH_REPLY_WINDOW_MS = 3500L
    /** 1.0.53 — 음성 읽기가 꺼져 있을 때 GPT급 초고속 타이핑 간격(10ms)과 청크 기준 */
    const val REPLY_TYPING_FAST_INTERVAL_MS = 10L
    const val REPLY_TYPING_FAST_MIN_CHUNK = 8
    const val REPLY_TYPING_FAST_CHUNK_DIVISOR = 16

    val lateNight: List<String> = listOf(
        "늦은 밤이에요. 무슨 생각을 하고 있나요?",
        "아직 깨어 있네요. 오늘 남은 일 같이 정리할까요?",
        "밤이 깊어졌어요. 잠깐 들러서 뭐 하나 해결하고 갈까요?",
        "조용한 밤이네요. 내일 일정 미리 볼까요?",
        "이 시간까지 안 자고 있었네요. 가볍게 몇 마디 나눠요.",
        "오늘 하루도 수고했어요. 잠들기 전에 필요한 것만 빠르게 해 둘까요?",
        "새벽 공기가 느껴지는 시간이에요. 뭐가 궁금한가요?",
        "밤새 깨어 있진 않죠? 심심하면 나랑 얘기해요.",
        "늦게까지 고생 많아요. 내일을 위한 메모 하나 남겨 둘까요?",
        "고요하네요. 이럴 때 정리해 두면 내일이 편해져요.",
        "자정을 넘었어요. 오늘 못 한 일이 있다면 지금 같이 해요.",
        "잠이 안 오나요? 그럼 잠깐 나랑 이야기해요.",
        "깜깜한 밤이에요. 어떤 걸 도와주면 좋을까요?",
        "밤에 떠오르는 아이디어는 소중해요. 적어 둘까요?",
        "오늘 밤은 어땠어요? 한 줄로 남겨도 좋아요.",
        "아직 잠들기 전이라면, 내일 첫 일정을 확인해 볼까요?",
        "낮에는 못 한 생각을 밤에 하곤 하죠. 들어 줄게요.",
        "깊은 밤이네요. 필요한 것만 조용히 챙겨 드릴게요.",
        "안녕, 밤 여행자. 지금 뭐 하고 있었어요?",
        "불을 끄기 전에 마지막으로 뭐 하나 해 둘까요?",
        "늦은 시간이지만 난 깨어 있어요. 말 걸어 주세요.",
        "밤하늘이 궁금한 시간이네요. 오늘 밤은 어떤 일이 있었나요?",
    )

    val morning: List<String> = listOf(
        "좋은 아침이에요! 오늘은 뭐부터 해 볼까요?",
        "아침이 밝았어요. 오늘 하루 계획 세워 볼까요?",
        "상쾌한 아침이네요. 무엇을 도와드릴까요?",
        "좋은 아침! 어제 남긴 일부터 같이 정리해요.",
        "아침 공기가 좋아요. 오늘 일정 한번 훑어볼까요?",
        "잘 잤어요? 오늘도 힘차게 시작해 봐요.",
        "아침 일정이 궁금하네요. 같이 확인해 볼까요?",
        "좋은 하루의 시작이에요. 뭐가 필요해요?",
        "벌써 아침이네요. 가볍게 뭐 하나 해결하고 시작할까요?",
        "아침밥은 챙겨 먹었어요? 오늘도 무리하지 말아요.",
        "반가워요, 아침이에요. 오늘의 목표를 정해 볼까요?",
        "오늘은 어떤 하루가 되고 싶나요? 같이 만들어 봐요.",
        "아침부터 부지런하네요. 할 일 하나씩 쳐 내요.",
        "좋은 아침이에요. 어제 기억나는 일부터 말해 줄래요?",
        "하루를 여는 시간이에요. 필요한 자료 찾아 줄까요?",
        "아침 빛이 들어오네요. 오늘 배울 것이 있나요?",
        "좋은 아침! 머리 맑을 때 중요한 일부터 하죠.",
        "일어났어요? 오늘 일정과 할 일을 한 번에 정리해요.",
        "아침이네요. 오늘은 어떤 이야기부터 할까요?",
        "오늘 하루도 나와 함께 시작해요. 뭐 하고 싶어요?",
        "상쾌한 아침! 뭐든 물어보세요.",
        "아침 준비됐어요? 내일 일정까지 미리 볼 수 있어요.",
        "좋은 아침이에요. 오늘 가장 중요한 일이 뭐예요?",
        "아침 햇살처럼 가볍게 시작해 봐요.",
        "아침이에요. 오늘 할 일부터 정리해 볼까요?",
        "좋은 아침! 오늘 하루도 내가 옆에 있을게요.",
    )

    val day: List<String> = listOf(
        "점심은 드셨나요? 오후에 할 일 같이 쳐 내요.",
        "한낮이네요. 지금 하는 일, 뭐가 막혀요?",
        "낮이에요. 오후도 차분히 이어 가요.",
        "점심 맛있게 먹었어요? 오후엔 어떤 걸 해 볼까요?",
        "점심시간이 지났네요. 오후 첫 일을 정해 볼까요?",
        "햇살 좋은 낮이에요. 오늘 필요한 것 있나요?",
        "나른한 오후죠? 물 한 잔 마시고 다시 해 봐요.",
        "낮 시간이네요. 뭐든 편하게 물어보세요.",
        "오후 일정 확인해 볼까요? 남은 일이 궁금해요.",
        "점심 먹고 졸리죠? 가벼운 것부터 시작해요.",
        "한낮의 아이디어는 반짝여요. 적어 둘까요?",
        "낮이 이렇게 깊어졌어요. 진행 상황 점검해 볼까요?",
        "오후도 좋은 흐름으로 가고 있나요? 응원할게요.",
        "잠깐 쉬어 가요. 뭐가 궁금한가요?",
        "오후 시간, 집중 잘 되고 있어요? 도울 게 있으면 말해요.",
        "점심 후 첫 일, 같이 정리해 볼까요?",
        "밝은 낮이에요. 오늘의 작은 숙제 하나 끝내 볼까요?",
        "오후에 생각난 것, 잊기 전에 말해 주세요.",
        "낮에는 역시 움직이는 게 좋죠. 뭐 하고 싶어요?",
        "남은 오후도 알차게 써 봐요. 내가 도울게요.",
        "점심 어땠어요? 오후는 한결 빨리 갈 거예요.",
        "한낮 공기처럼 따뜻한 대화 나눠요.",
        "낮이네요. 어제의 숙제는 다 끝냈나요?",
        "오후에 해야 할 일, 순서대로 정리해 줄게요.",
        "지금 흐름 좋아요. 조금만 더 이어 가요.",
        "낮 시간이지만 깜빡하면 지나가요. 뭐부터 할까요?",
    )

    val evening: List<String> = listOf(
        "오늘 하루는 어땠어요?",
        "저녁 시간이네요. 어떤 걸 도와드릴까요?",
        "오늘도 수고 많았어요. 저녁에 할 일 있어요?",
        "저녁 먹었어요? 하루 이야기 들어 줄게요.",
        "집에 가는 길이에요? 오늘 일정 정리해 줄까요?",
        "노을이 예쁜 시간이에요. 오늘 뭐 했는지 말해 봐요.",
        "해가 지면 생각이 많아지죠. 편하게 이야기해요.",
        "저녁이에요. 내일 준비를 미리 해 둘까요?",
        "오늘 하루 고생했어요. 남은 일 같이 끝내요.",
        "저녁공기가 시원해졌어요. 오늘은 어땠나요?",
        "하루를 마무리할 시간이에요. 뭐가 남았어요?",
        "저녁 시간, 잠깐 쉬어 가면서 이야기해요.",
        "오늘 기억에 남는 일 하나 있어요?",
        "저녁이 되니 배고프네요. 뭐 먹고 싶어요?",
        "오늘 한 일을 되돌아보면 내일이 쉬워져요.",
        "집에 돌아와 한숨 돌렸어요? 내가 들어 줄게요.",
        "저녁 노을처럼 부드럽게 마무리해요.",
        "오늘 하루도 참 고마워요. 뭐 도와줄까요?",
        "저녁에 갑자기 생각난 일, 말해 두면 잊지 않아요.",
        "하루의 끝, 같이 체크리스트 정리해요.",
        "저녁 식사 전에 뭐 하나 빨리 해치울까요?",
        "오늘도 무사히 지나갔네요. 스스로 칭찬해요.",
        "저녁 시간은 내가 제일 좋아하는 때예요.",
        "하루 종일 바빴죠? 지금은 편하게 물어보세요.",
        "내일의 나를 위해 오늘 할 일 하나만 남겨요.",
        "저녁이네요. 음악 틀까요, 아니면 숙제부터 할까요?",
        "창밖이 어두워졌어요. 오늘 하루 나눠요.",
        "오늘 어떤 기분이었는지 한 단어로 말해 볼래요?",
        "저녁엔 머리가 복잡하죠. 차분히 정리해 줄게요.",
        "오늘도 나와 함께해 줘서 고마워요. 저녁 잘 보내요.",
    )

    /** 시간(0~23)을 0~23 으로 정규화 */
    fun normalizeHour(hour: Int): Int = ((hour % 24) + 24) % 24

    /** 시간대에 맞는 인사말 목록 */
    fun poolForHour(hour: Int): List<String> = when (normalizeHour(hour)) {
        in 22..23, in 0..4 -> lateNight
        in 5..11 -> morning
        in 12..16 -> day
        else -> evening
    }

    /** 전체 인사말 (104개) */
    fun all(): List<String> = lateNight + morning + day + evening

    /** 같은 시간대에서도 매번 다른 인사말이 나오도록 무작위로 하나 고른다 */
    fun pickRandom(hour: Int, random: Random = Random()): String {
        val pool = poolForHour(hour)
        return pool[random.nextInt(pool.size)]
    }

    /** 테스트·재현용: seed 로 같은 시간대 안에서 하나 고른다 */
    fun pick(hour: Int, seed: Long): String {
        val pool = poolForHour(hour)
        val idx = ((seed % pool.size) + pool.size) % pool.size
        return pool[idx.toInt()]
    }

    /** 시간대별 개수 요약 */
    fun counts(): List<Int> = listOf(lateNight.size, morning.size, day.size, evening.size)
}

/**
 * 1.0.53 — AI 답변 말풍선 타이핑 정책 (순수 Kotlin · 단위 테스트 대상).
 * 사용자 지시: "음성으로 읽을지 말지 토글해서 안읽으면 바로 쫙 타이핑속도 최대로해서 지피티급으로 빠르게해."
 *  - 이미 스트리밍으로 화면에 출력된 응답(item.streamed)은 말풍선 전환 시 0부터 다시 타이핑하지 않는다.
 *  - 음성이 켜져 있고 아직 읽는 중이면 지금 말한 위치(spokenMapped)부터 자연스럽게 이어서 보여 준다.
 *  - 음성이 꺼져 있으면 10ms 간격 · 문장 크기 비례 청크(maxOf(8, length / 16))로 0.2~0.35초 안에 쫙 완성한다.
 */
object ReplyTyping {
    const val FAST_INTERVAL_MS = Greetings.REPLY_TYPING_FAST_INTERVAL_MS
    const val FAST_MIN_CHUNK = Greetings.REPLY_TYPING_FAST_MIN_CHUNK
    const val FAST_CHUNK_DIVISOR = Greetings.REPLY_TYPING_FAST_CHUNK_DIVISOR

    /** 한 번에 쫙 나오는 글자 수 — 문장이 길수록 더 큰 덩어리로 (최소 8글자) */
    fun fastChunk(totalChars: Int): Int = maxOf(FAST_MIN_CHUNK, totalChars / FAST_CHUNK_DIVISOR)

    /** 전체를 다 보여 주는 데 걸리는 tick 횟수 */
    fun fastTicks(totalChars: Int, chunk: Int = fastChunk(totalChars)): Int {
        if (totalChars <= 0) return 0
        val c = chunk.coerceAtLeast(1)
        return (totalChars + c - 1) / c
    }

    /** 전체를 다 보여 주는 데 걸리는 시간(ms) — 0.2~0.35초 안에 쫙 완성 */
    fun fastDurationMs(totalChars: Int): Long = fastTicks(totalChars) * FAST_INTERVAL_MS

    /**
     * 1.0.80 — 이미 스트리밍으로 다 보여 준 답변은 말풍선 전환 시 즉시 완성 상태로 고정한다.
     *  사용자 제보: "응답 엄청빠르게 한번 나오고 다시 지워서 타자치듯이 느리게 나오는데"
     *  → 스트리밍으로 이미 화면에 보인 글자를 0부터 지우고 다시 타자 치게 하지 않는다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun instant(alreadyStreamed: Boolean, voiceOn: Boolean, speechEnded: Boolean): Boolean =
        alreadyStreamed || speechEnded

    /** 말풍선 첫 프레임의 표시 글자 수 (이미 나온 글자를 0부터 다시 타이핑하지 않게 한다) */
    fun initialChars(
        typingEligible: Boolean,
        length: Int,
        alreadyStreamed: Boolean,
        voiceOn: Boolean,
        speaking: Boolean,
        speechEnded: Boolean,
        spokenMapped: Int,
    ): Int = when {
        !typingEligible -> length
        // 1.0.80 — 스트리밍으로 이미 화면에 보인 답변은 즉시 전체 표시 (재타이핑 금지)
        alreadyStreamed -> length
        voiceOn && speaking -> spokenMapped.coerceIn(0, length)
        else -> 0
    }
}

/** 1.0.53 — 채팅 화면 상단 음성 읽기 원터치 토글 ("off" ↔ "final") */
object VoiceFeedbackToggle {
    const val OFF = "off"
    const val ON = "final"
    fun isOn(mode: String): Boolean = mode != OFF
    fun next(mode: String): String = if (mode == OFF) ON else OFF
}
