package com.nexus.agent.agent

import com.nexus.agent.data.ChatSession

/**
 * 1.0.97 — 아티팩트 [AI로 수정]·오류 배너 수정 요청이 **원래 그 아티팩트가 있던 대화방**으로만 가게 하는 순수 라우팅 정책.
 *
 *  - 요청한 방 id(sessionId)가 있으면 반드시 그 방으로 (현재 보고 있는 방이 아니면 switchSession 으로 먼저 맞춘다).
 *  - sessionId 가 없으면 지금 보고 있는 방(_activeSessionId).
 *  - 자동화 협업실(mode="team") 방은 AgentEngine 소유가 아니므로 절대 다른 홈 채팅방으로 몰래 보내지 않고 막는다.
 *  - 요청한 방이 저장소에 없으면 엉뚱한 방에 보내지 않고 막는다.
 */
sealed class ArtifactRoute {
    data class Use(val sessionId: Long, val switchNeeded: Boolean) : ArtifactRoute()
    data class Blocked(val message: String) : ArtifactRoute()
}

object ArtifactRouting {
    const val TEAM_BLOCK_MESSAGE = "자동화 협업실 아티팩트는 일반 채팅방으로 보내지 않아. 자동화 화면에서 이어서 수정해 줘."
    const val MISSING_BLOCK_MESSAGE = "원래 대화방을 찾을 수 없어서 수정 요청을 보내지 않았어."
    const val EMPTY_BLOCK_MESSAGE = "수정 요청을 보낼 대화방이 없어서 보내지 않았어."

    fun resolve(requested: Long?, active: Long?, rooms: List<Pair<Long, String>>): ArtifactRoute {
        val target = if (requested != null) {
            requested.takeIf { it > 0L } ?: return ArtifactRoute.Blocked(MISSING_BLOCK_MESSAGE)
        } else {
            active?.takeIf { it > 0L } ?: return ArtifactRoute.Blocked(EMPTY_BLOCK_MESSAGE)
        }
        val mode = rooms.firstOrNull { it.first == target }?.second
            ?: return ArtifactRoute.Blocked(MISSING_BLOCK_MESSAGE)
        if (!AutomationChatGuard.canAgentUseRoom(mode)) return ArtifactRoute.Blocked(TEAM_BLOCK_MESSAGE)
        return ArtifactRoute.Use(target, switchNeeded = target != active)
    }

    fun roomsOf(sessions: List<ChatSession>): List<Pair<Long, String>> = sessions.map { it.id to it.mode }
}
