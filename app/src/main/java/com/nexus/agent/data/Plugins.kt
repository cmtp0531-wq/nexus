package com.nexus.agent.data

import android.content.Context
import org.json.JSONObject

/**
 * 1.0.25 — 플러그인은 '외부 서비스·앱 연동(커넥터)'이다. (AI 내장 기능이 아니다)
 *  - EXTENDED (외부 서비스 연동 · 커넥터): 사람들이 가장 자주 쓰는 외부 서비스·앱 100개 이상.
 *    · API_TOKEN: 토큰을 연결해 실제 API 로 읽기·편집(파일 커밋, 이슈, 노션 블록, 슬랙/디스코드 메시지, Gmail 발송, 웹훅).
 *    · APP_WEB: 앱·공식 웹을 에이전트가 직접 열어 접근성 화면 조작으로 편집·실행 (Canva, Google Docs, 배달의민족, 쿠팡 …).
 *  - BUILTIN (기기 기본 능력 · 내장 기능): 웹 검색·날씨·캘린더·알람·연락처·문서 생성·화면 조작·Agnes 동영상.
 *    앱 안에 이미 들어 있는 기본 동작이라 플러그인 화면에서는 하단 접이식 '기기 기본 능력'에 모아 둔다.
 */
enum class PluginGroup(val label: String) {
    EXTENDED("외부 서비스 연동 (커넥터)"),
    BUILTIN("기기 기본 능력 · 내장 기능"),
}

/** 외부 서비스 카테고리 6개 */
enum class PluginCategory(val label: String, val chip: String) {
    DEV("개발·클라우드", "개발"),
    DOCS("문서·디자인", "문서/디자인"),
    COMM("소통·메일·일정", "소통"),
    PRODUCTIVITY("생산성·협업", "생산성"),
    MEDIA("미디어·학습", "미디어"),
    KOREA("한국 생활·쇼핑·지도", "한국생활"),
}

/** 연결 방식: api_token(토큰으로 실제 API 호출) 또는 app_web(앱·공식 웹을 열어 화면 조작으로 직접 편집·실행) */
enum class PluginConnection(val key: String, val label: String) {
    API_TOKEN("api_token", "API 토큰"),
    APP_WEB("app_web", "앱·웹 직접 조작"),
}

/**
 * 플러그인 정의. [glyph] 는 UI 에서 Glyph enum 이름으로 바꿔 모노크롬 벡터 아이콘으로 그린다.
 */
data class PluginDef(
    val id: String,
    val name: String,
    val description: String,
    val group: PluginGroup,
    val glyph: String,
    /** 이 플러그인에 필요한 SecureStore 키 이름 (없으면 키 불필요) */
    val keyName: String? = null,
    /** 키가 필수인지 (false 면 키 없이도 공개 조회·앱·웹 직접 편집이 가능) */
    val keyRequired: Boolean = keyName != null,
    val keyLabel: String = "",
    val keyHint: String = "",
    val keyUrl: String = "",
    val defaultOn: Boolean = true,
    val category: PluginCategory? = null,
    val connection: PluginConnection = PluginConnection.APP_WEB,
    /** 공식 웹 주소 */
    val url: String = "",
    /** Android 앱 패키지 (있으면 앱으로 먼저 열고, 없으면 웹으로 연다) */
    val appPackage: String = "",
    /** Android 앱 표시 이름 */
    val appName: String = "",
)

object PluginRegistry {
    const val KEY_AGNES = "key_agnes"
    const val KEY_GITHUB = "key_github"
    const val KEY_GMAIL = "key_gmail"
    const val KEY_GOOGLE = "key_google"
    const val KEY_CANVA = "key_canva"
    const val KEY_NOTION = "key_notion"
    const val KEY_SLACK = "key_slack"
    const val KEY_DISCORD = "key_discord"
    const val KEY_WEBHOOK = "key_webhook"

    private fun webDesc(name: String, url: String, appName: String): String {
        val host = url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
        val app = if (appName.isNotBlank()) "앱($appName) 또는 " else ""
        return "$name ${app}공식 웹($host)을 에이전트가 바로 열어 화면을 읽고 접근성 조작으로 직접 편집·실행해요."
    }

    private fun conn(
        id: String, name: String, cat: PluginCategory, connection: PluginConnection,
        url: String, appPackage: String = "", appName: String = "",
        desc: String = "",
        glyph: String = when (cat) {
            PluginCategory.DEV -> "CODE"
            PluginCategory.DOCS -> "DOC"
            PluginCategory.COMM -> "MAIL"
            PluginCategory.PRODUCTIVITY -> "LIST"
            PluginCategory.MEDIA -> "PLAY"
            PluginCategory.KOREA -> "PIN"
        },
        keyName: String? = null, keyRequired: Boolean = false,
        keyLabel: String = "", keyHint: String = "", keyUrl: String = "",
        defaultOn: Boolean = false,
    ): PluginDef = PluginDef(
        id = id, name = name,
        description = desc.ifBlank {
            if (connection == PluginConnection.APP_WEB) webDesc(name, url, appName)
            else "$name API 로 자료를 읽고 직접 편집·전송해요."
        },
        group = PluginGroup.EXTENDED, glyph = glyph,
        keyName = keyName, keyRequired = keyRequired, keyLabel = keyLabel, keyHint = keyHint, keyUrl = keyUrl,
        defaultOn = defaultOn, category = cat, connection = connection,
        url = url, appPackage = appPackage, appName = appName,
    )

    /** 외부 서비스·앱 커넥터 104종 (사람들이 가장 자주 쓰는 서비스) */
    val connectors: List<PluginDef> = listOf(
        // ─────────── 개발·클라우드 (19) ───────────
        conn(
            "github", "GitHub", PluginCategory.DEV, PluginConnection.API_TOKEN,
            "https://github.com", "com.github.android", "GitHub",
            desc = "저장소·코드를 읽고, 토큰을 연결하면 파일 생성·수정 커밋(github_edit)과 이슈 작성(github_issue)까지 실제로 편집해요.",
            glyph = "GITHUB", keyName = KEY_GITHUB, keyRequired = false,
            keyLabel = "GitHub 토큰 (편집에 필요)", keyHint = "ghp_… 또는 github_pat_… (없으면 공개 저장소 읽기만)",
            keyUrl = "https://github.com/settings/tokens", defaultOn = true,
        ),
        conn("webhook", "외부 웹훅 (Webhook)", PluginCategory.DEV, PluginConnection.API_TOKEN, "https://webhook.site", glyph = "LINK",
            desc = "예약·작업 결과를 정해 둔 외부 자동화 주소로 POST 전송해요.",
            keyName = KEY_WEBHOOK, keyRequired = true, keyLabel = "웹훅 URL", keyHint = "https://…"),
        conn("gitlab", "GitLab", PluginCategory.DEV, PluginConnection.APP_WEB, "https://gitlab.com", "com.gitlab.androidapp", "GitLab"),
        conn("bitbucket", "Bitbucket", PluginCategory.DEV, PluginConnection.APP_WEB, "https://bitbucket.org"),
        conn("vercel", "Vercel", PluginCategory.DEV, PluginConnection.APP_WEB, "https://vercel.com"),
        conn("netlify", "Netlify", PluginCategory.DEV, PluginConnection.APP_WEB, "https://app.netlify.com"),
        conn("firebase", "Firebase", PluginCategory.DEV, PluginConnection.APP_WEB, "https://console.firebase.google.com"),
        conn("supabase", "Supabase", PluginCategory.DEV, PluginConnection.APP_WEB, "https://supabase.com/dashboard"),
        conn("cloudflare", "Cloudflare", PluginCategory.DEV, PluginConnection.APP_WEB, "https://dash.cloudflare.com"),
        conn("aws", "AWS", PluginCategory.DEV, PluginConnection.APP_WEB, "https://console.aws.amazon.com"),
        conn("google_cloud", "Google Cloud", PluginCategory.DEV, PluginConnection.APP_WEB, "https://console.cloud.google.com"),
        conn("docker_hub", "Docker Hub", PluginCategory.DEV, PluginConnection.APP_WEB, "https://hub.docker.com"),
        conn("linear", "Linear", PluginCategory.DEV, PluginConnection.APP_WEB, "https://linear.app"),
        conn("jira", "Jira", PluginCategory.DEV, PluginConnection.APP_WEB, "https://www.atlassian.com/software/jira"),
        conn("sentry", "Sentry", PluginCategory.DEV, PluginConnection.APP_WEB, "https://sentry.io"),
        conn("postman", "Postman", PluginCategory.DEV, PluginConnection.APP_WEB, "https://www.postman.com"),
        conn("replit", "Replit", PluginCategory.DEV, PluginConnection.APP_WEB, "https://replit.com"),
        conn("huggingface", "Hugging Face", PluginCategory.DEV, PluginConnection.APP_WEB, "https://huggingface.co"),
        conn("kaggle", "Kaggle", PluginCategory.DEV, PluginConnection.APP_WEB, "https://www.kaggle.com"),

        // ─────────── 문서·디자인 (19) ───────────
        conn(
            "canva", "Canva (캔바)", PluginCategory.DOCS, PluginConnection.APP_WEB,
            "https://www.canva.com", "com.canva.editor", "Canva",
            desc = "Canva 앱·웹을 바로 열어 화면 조작 에이전트가 직접 들어가 디자인·텍스트를 편집해요. Canva Connect API 토큰이 있으면 디자인 조회도 함께 해요.",
            glyph = "CANVA", keyName = KEY_CANVA, keyRequired = false,
            keyLabel = "Canva Connect API 토큰 (선택)", keyHint = "Canva Connect 토큰 (없어도 앱·웹 직접 편집 가능)",
            keyUrl = "https://www.canva.com/developers/", defaultOn = true,
        ),
        conn("figma", "Figma", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.figma.com", "com.figma.mirror", "Figma"),
        conn(
            "notion", "Notion (노션)", PluginCategory.DOCS, PluginConnection.API_TOKEN,
            "https://www.notion.so", "notion.id", "Notion",
            desc = "Notion API 토큰으로 페이지·DB를 검색·읽기(notion_search·notion_read)하고 새 글 작성·블록 추가(notion_append)까지 실제로 편집해요.",
            glyph = "NOTION", keyName = KEY_NOTION, keyRequired = true, keyLabel = "Notion Integration 토큰",
            keyHint = "ntn_… 또는 secret_…", keyUrl = "https://www.notion.so/my-integrations",
        ),
        conn(
            "google_docs", "Google Docs", PluginCategory.DOCS, PluginConnection.APP_WEB,
            "https://docs.google.com/document/u/0/", "com.google.android.apps.docs.editors.docs", "Google Docs",
            desc = "구글 독스 앱·웹을 바로 열어(docs_open_edit) 화면 조작 에이전트가 문서를 직접 읽고 편집해요.",
            glyph = "GOOGLE", defaultOn = true,
        ),
        conn("google_sheets", "Google Sheets", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://docs.google.com/spreadsheets/u/0/", "com.google.android.apps.docs.editors.sheets", "Google Sheets"),
        conn("google_slides", "Google Slides", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://docs.google.com/presentation/u/0/", "com.google.android.apps.docs.editors.slides", "Google Slides"),
        conn("google_drive", "Google Drive", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://drive.google.com/", "com.google.android.apps.docs", "Google Drive"),
        conn("ms_word", "MS Word", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.office.com/launch/word", "com.microsoft.office.word", "Word"),
        conn("ms_excel", "MS Excel", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.office.com/launch/excel", "com.microsoft.office.excel", "Excel"),
        conn("ms_powerpoint", "MS PowerPoint", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.office.com/launch/powerpoint", "com.microsoft.office.powerpoint", "PowerPoint"),
        conn("onedrive", "OneDrive", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://onedrive.live.com", "com.microsoft.skydrive", "OneDrive"),
        conn("dropbox", "Dropbox", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.dropbox.com", "com.dropbox.android", "Dropbox"),
        conn("box", "Box", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://app.box.com", "com.box.android", "Box"),
        conn("obsidian", "Obsidian", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://obsidian.md", "md.obsidian", "Obsidian"),
        conn("miro", "Miro", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://miro.com", "com.realtimeboard", "Miro"),
        conn("framer", "Framer", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.framer.com"),
        conn("webflow", "Webflow", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://webflow.com"),
        conn("adobe_express", "Adobe Express", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.adobe.com/express/"),
        conn("hwp", "한컴오피스 한글(HWP)", PluginCategory.DOCS, PluginConnection.APP_WEB, "https://www.hancom.com", "com.hancom.office.editor.m", "한컴오피스"),

        // ─────────── 소통·메일·일정 (18) ───────────
        conn(
            "gmail", "Gmail", PluginCategory.COMM, PluginConnection.API_TOKEN,
            "https://mail.google.com", "com.google.android.gm", "Gmail",
            desc = "Google OAuth 토큰으로 메일을 검색·읽고 발송(gmail_search·gmail_send)하며, 토큰이 없어도 Gmail 앱·웹을 바로 열어 화면에서 직접 확인·작성해요.",
            glyph = "MAIL", keyName = KEY_GOOGLE, keyRequired = false,
            keyLabel = "Google OAuth 토큰 (선택)", keyHint = "ya29.… OAuth 액세스 토큰 (없어도 Gmail 앱·웹 직접 조작)",
            keyUrl = "https://developers.google.com/oauthplayground", defaultOn = true,
        ),
        conn("outlook", "Outlook", PluginCategory.COMM, PluginConnection.APP_WEB, "https://outlook.live.com", "com.microsoft.office.outlook", "Outlook"),
        conn("naver_mail", "네이버 메일", PluginCategory.COMM, PluginConnection.APP_WEB, "https://mail.naver.com", "com.nhn.android.mail", "네이버 메일"),
        conn("kakao_talk", "카카오톡", PluginCategory.COMM, PluginConnection.APP_WEB, "https://accounts.kakao.com", "com.kakao.talk", "카카오톡"),
        conn(
            "slack", "Slack (슬랙)", PluginCategory.COMM, PluginConnection.API_TOKEN,
            "https://app.slack.com", "com.Slack", "Slack",
            desc = "Bot 토큰으로 채널 목록을 조회(slack_channels)하고 채널에 메시지를 전송(slack_send)해요.",
            glyph = "SLACK", keyName = KEY_SLACK, keyRequired = true, keyLabel = "Slack Bot 토큰",
            keyHint = "xoxb-…", keyUrl = "https://api.slack.com/apps",
        ),
        conn(
            "discord", "Discord", PluginCategory.COMM, PluginConnection.API_TOKEN,
            "https://discord.com/app", "com.discord", "Discord",
            desc = "Bot 토큰으로 채널에 메시지를 전송(discord_send)하고, 앱·웹을 바로 열어 화면에서 직접 대화해요.",
            glyph = "CONTACT", keyName = KEY_DISCORD, keyRequired = true, keyLabel = "Discord Bot 토큰",
            keyHint = "Bot 토큰 (Developer Portal → Bot)", keyUrl = "https://discord.com/developers/applications",
        ),
        conn("teams", "Microsoft Teams", PluginCategory.COMM, PluginConnection.APP_WEB, "https://teams.microsoft.com", "com.microsoft.teams", "Teams"),
        conn("zoom", "Zoom", PluginCategory.COMM, PluginConnection.APP_WEB, "https://zoom.us", "us.zoom.videomeetings", "Zoom"),
        conn("google_meet", "Google Meet", PluginCategory.COMM, PluginConnection.APP_WEB, "https://meet.google.com", "com.google.android.apps.tachyon", "Google Meet"),
        conn("google_calendar", "Google Calendar", PluginCategory.COMM, PluginConnection.APP_WEB, "https://calendar.google.com", "com.google.android.calendar", "Google Calendar"),
        conn("telegram", "Telegram", PluginCategory.COMM, PluginConnection.APP_WEB, "https://web.telegram.org", "org.telegram.messenger", "Telegram"),
        conn("whatsapp", "WhatsApp", PluginCategory.COMM, PluginConnection.APP_WEB, "https://web.whatsapp.com", "com.whatsapp", "WhatsApp"),
        conn("line", "LINE", PluginCategory.COMM, PluginConnection.APP_WEB, "https://line.me", "jp.naver.line.android", "LINE"),
        conn("instagram", "Instagram", PluginCategory.COMM, PluginConnection.APP_WEB, "https://www.instagram.com", "com.instagram.android", "Instagram"),
        conn("x", "X (트위터)", PluginCategory.COMM, PluginConnection.APP_WEB, "https://x.com", "com.twitter.android", "X"),
        conn("threads", "Threads", PluginCategory.COMM, PluginConnection.APP_WEB, "https://www.threads.net", "com.instagram.barcelona", "Threads"),
        conn("linkedin", "LinkedIn", PluginCategory.COMM, PluginConnection.APP_WEB, "https://www.linkedin.com", "com.linkedin.android", "LinkedIn"),
        conn("band", "밴드", PluginCategory.COMM, PluginConnection.APP_WEB, "https://band.us", "com.nhn.android.band", "밴드"),

        // ─────────── 생산성·협업 (16) ───────────
        conn("trello", "Trello", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://trello.com", "com.trello", "Trello"),
        conn("asana", "Asana", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://app.asana.com", "com.asana.app", "Asana"),
        conn("monday", "Monday.com", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://monday.com", "com.monday.monday", "monday.com"),
        conn("clickup", "ClickUp", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://app.clickup.com", "com.clickup.mobile", "ClickUp"),
        conn("todoist", "Todoist", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://todoist.com", "com.todoist", "Todoist"),
        conn("ticktick", "TickTick", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://ticktick.com", "com.ticktick.task", "TickTick"),
        conn("airtable", "Airtable", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://airtable.com", "com.formagrid.airtable", "Airtable"),
        conn("coda", "Coda", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://coda.io", "com.coda.android", "Coda"),
        conn("evernote", "Evernote", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://evernote.com", "com.evernote", "Evernote"),
        conn("google_tasks", "Google Tasks", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://tasks.google.com", "com.google.android.apps.tasks", "Google Tasks"),
        conn("google_keep", "Google Keep", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://keep.google.com", "com.google.android.keep", "Google Keep"),
        conn("google_forms", "Google Forms", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://docs.google.com/forms/u/0/", "com.google.android.apps.docs", "Google Forms"),
        conn("typeform", "Typeform", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://www.typeform.com"),
        conn("calendly", "Calendly", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://calendly.com"),
        conn("confluence", "Confluence", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://www.atlassian.com/software/confluence"),
        conn("zapier", "Zapier", PluginCategory.PRODUCTIVITY, PluginConnection.APP_WEB, "https://zapier.com"),

        // ─────────── 미디어·학습 (15) ───────────
        conn("youtube", "YouTube", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.youtube.com", "com.google.android.youtube", "YouTube"),
        conn("spotify", "Spotify", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://open.spotify.com", "com.spotify.music", "Spotify"),
        conn("youtube_music", "YouTube Music", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://music.youtube.com", "com.google.android.apps.youtube.music", "YouTube Music"),
        conn("apple_music", "Apple Music", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://music.apple.com", "com.apple.android.music", "Apple Music"),
        conn("twitch", "Twitch", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.twitch.tv", "tv.twitch.android.app", "Twitch"),
        conn("netflix", "Netflix", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.netflix.com", "com.netflix.mediaclient", "Netflix"),
        conn("capcut", "CapCut", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.capcut.com", "com.lemon.lvoverseas", "CapCut"),
        conn("tiktok", "TikTok", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.tiktok.com", "com.zhiliaoapp.musically", "TikTok"),
        conn("reddit", "Reddit", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.reddit.com", "com.reddit.frontpage", "Reddit"),
        conn("medium", "Medium", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://medium.com", "com.medium.reader", "Medium"),
        conn("velog", "Velog", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://velog.io"),
        conn("tistory", "Tistory", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.tistory.com", "net.daum.android.tistory", "Tistory"),
        conn("quizlet", "Quizlet", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://quizlet.com", "com.quizlet.quizletandroid", "Quizlet"),
        conn("duolingo", "Duolingo", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://www.duolingo.com", "com.duolingo", "Duolingo"),
        conn("anki", "AnkiDroid", PluginCategory.MEDIA, PluginConnection.APP_WEB, "https://apps.ankiweb.net", "com.ichi2.anki", "AnkiDroid"),

        // ─────────── 한국 생활·쇼핑·지도 (17) ───────────
        conn("naver_map", "네이버 지도", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://map.naver.com", "com.nhn.android.nmap", "네이버 지도"),
        conn("kakao_map", "카카오맵", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://map.kakao.com", "net.daum.android.map", "카카오맵"),
        conn("tmap", "티맵", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://tmap.life", "com.skt.tmap.ku", "T map"),
        conn("coupang", "쿠팡", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.coupang.com", "com.coupang.mobile", "쿠팡"),
        conn("naver", "네이버", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.naver.com", "com.nhn.android.search", "네이버"),
        conn("baemin", "배달의민족", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.baemin.com", "com.sampleapp", "배달의민족"),
        conn("yogiyo", "요기요", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.yogiyo.co.kr", "com.fineapp.yogiyo", "요기요"),
        conn("danggeun", "당근", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.daangn.com", "com.towneers.www", "당근"),
        conn("musinsa", "무신사", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.musinsa.com", "com.musinsa.store", "무신사"),
        conn("oliveyoung", "올리브영", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.oliveyoung.co.kr", "com.oliveyoung.co.kr", "올리브영"),
        conn("toss", "토스", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://toss.im", "viva.republica.toss", "토스"),
        conn("kakao_pay", "카카오페이", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.kakaopay.com", "com.kakaopay.app", "카카오페이"),
        conn("naver_pay", "네이버페이", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://pay.naver.com", "com.nhn.android.naverpayapp", "네이버페이"),
        conn("korail", "코레일톡", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.letskorail.com", "com.korail.talk", "코레일톡"),
        conn("srt", "SRT", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://etk.srail.kr", "kr.co.srail.srt", "SRT"),
        conn("yanolja", "야놀자", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.yanolja.com", "com.yanolja.main", "야놀자"),
        conn("yeogi", "여기어때", PluginCategory.KOREA, PluginConnection.APP_WEB, "https://www.goodchoice.kr", "com.goodchoice.android.ohmyhotel", "여기어때"),
    )

    /** 기기 기본 능력 · 내장 기능 8종 (접이식 하단 영역) */
    val builtins: List<PluginDef> = listOf(
        PluginDef(
            "web_search", "실시간 웹 검색 & 페이지 요약",
            "최신 뉴스·정보를 실제로 검색하고 페이지 본문을 읽어 출처와 함께 심층 보고서로 정리해요.",
            PluginGroup.BUILTIN, "GLOBE",
        ),
        PluginDef(
            "weather", "실시간 날씨",
            "Open-Meteo 무료 API로 지금 날씨와 오늘·내일 예보를 알려줘요.",
            PluginGroup.BUILTIN, "SUN",
        ),
        PluginDef(
            "calendar", "기기 캘린더",
            "기기 캘린더의 일정을 조회하고 새 일정을 추가해요.",
            PluginGroup.BUILTIN, "SCHEDULE",
        ),
        PluginDef(
            "alarm", "알람 · 타이머",
            "기기 알람을 맞추고 타이머를 시작해요.",
            PluginGroup.BUILTIN, "CLOCK",
        ),
        PluginDef(
            "contacts", "연락처 · 위치 · 클립보드",
            "연락처 검색, 내 위치 확인, 클립보드 읽기를 해요.",
            PluginGroup.BUILTIN, "CONTACT",
        ),
        PluginDef(
            "docx", "문서(.docx) 생성",
            "보고서·과제를 Word 문서(.docx)로 만들어 채팅 다운로드 카드로 전달해요.",
            PluginGroup.BUILTIN, "DOC",
        ),
        PluginDef(
            "screen_agent", "화면 조작 에이전트",
            "접근성으로 화면을 읽고 앱을 직접 조작해요.",
            PluginGroup.BUILTIN, "TOUCH",
        ),
        PluginDef(
            "agnes_media", "Agnes 동영상",
            "Agnes AI(agnes-video-2.5-flash)로 4~12초 동영상을 만들어요. 이미지 생성은 나노바나나(Google Gemini 키)가 맡아요.",
            PluginGroup.BUILTIN, "VIDEO",
            keyName = KEY_AGNES, keyRequired = true, keyLabel = "Agnes AI API 키 (동영상)",
            keyHint = "Agnes AI API 키 (설정에서도 관리)",
            defaultOn = false,
        ),
    )

    /** 전체 목록: 외부 서비스 커넥터(104) + 기기 기본 능력(8) = 112종 */
    val all: List<PluginDef> = connectors + builtins

    fun byId(id: String): PluginDef? = all.firstOrNull { it.id == id }

    /** 사용자가 부른 이름(서비스명·앱 이름·id)으로 커넥터 찾기 */
    fun findConnector(query: String): PluginDef? {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return null
        return connectors.firstOrNull { it.id.equals(q, true) }
            ?: connectors.firstOrNull { it.name.lowercase() == q || it.appName.lowercase() == q }
            ?: connectors.firstOrNull { it.name.lowercase().contains(q) || it.appName.lowercase().contains(q) || q.contains(it.name.lowercase()) }
    }

    fun defaultStates(): Map<String, Boolean> = all.associate { it.id to it.defaultOn }

    fun encodeStates(map: Map<String, Boolean>): String {
        val o = JSONObject()
        all.forEach { d -> o.put(d.id, map[d.id] ?: d.defaultOn) }
        return o.toString()
    }

    /** 저장된 JSON 에서 상태를 읽는다. 저장 안 된 플러그인은 기본값으로 채운다. */
    fun decodeStates(json: String?): Map<String, Boolean> {
        val defs = defaultStates().toMutableMap()
        if (json.isNullOrBlank()) return defs
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return defs
        all.forEach { d -> if (o.has(d.id)) defs[d.id] = o.optBoolean(d.id, d.defaultOn) }
        return defs
    }

    /** 플러그인이 지금 실제로 쓸 수 있는 상태인지 (켜짐 + 필요한 키가 있음) */
    fun isUsable(d: PluginDef, states: Map<String, Boolean>, hasKey: (String) -> Boolean): Boolean {
        if (states[d.id] == false) return false
        val kn = d.keyName
        if (kn != null && d.keyRequired) return hasKey(kn)
        return true
    }
}

/** 플러그인 켜짐 상태 저장소 (SharedPreferences) */
class PluginStore(context: Context) {
    private val prefs = context.getSharedPreferences("nexus_plugins", Context.MODE_PRIVATE)
    private val _states = kotlinx.coroutines.flow.MutableStateFlow(
        PluginRegistry.decodeStates(prefs.getString("states", null))
    )
    val states: kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>> = _states

    /** 1.0.56 — 인앱 WebView 로그인으로 연동된 서비스 id 목록 */
    private val _linked = kotlinx.coroutines.flow.MutableStateFlow(loadLinked())
    val linked: kotlinx.coroutines.flow.StateFlow<Set<String>> = _linked

    /** 1.0.56 — 플러그인 상태가 바뀔 때 동기화(FirebaseSync)에 알린다 */
    var onChange: (() -> Unit)? = null

    private fun loadLinked(): Set<String> =
        prefs.getStringSet("web_linked", emptySet()).orEmpty().toSet()

    fun isEnabled(id: String): Boolean = _states.value[id] ?: (PluginRegistry.byId(id)?.defaultOn ?: false)

    fun setEnabled(id: String, on: Boolean) {
        val next = _states.value.toMutableMap()
        next[id] = on
        _states.value = next
        prefs.edit().putString("states", PluginRegistry.encodeStates(next)).apply()
        onChange?.invoke()
    }

    /** 1.0.56 — 클라우드에서 받은 플러그인 상태를 반영한다 (업로드 역호출 없음) */
    fun applyStates(map: Map<String, Boolean>) {
        if (map.isEmpty()) return
        val next = _states.value.toMutableMap()
        map.forEach { (k, v) -> if (PluginRegistry.byId(k) != null) next[k] = v }
        _states.value = next
        prefs.edit().putString("states", PluginRegistry.encodeStates(next)).apply()
    }

    fun isWebLinked(id: String): Boolean = id in _linked.value

    fun setWebLinked(id: String, on: Boolean) {
        val next = _linked.value.toMutableSet()
        if (on) next.add(id) else next.remove(id)
        _linked.value = next
        prefs.edit().putStringSet("web_linked", next).apply()
    }

    fun reset() {
        val d = PluginRegistry.defaultStates()
        _states.value = d
        prefs.edit().putString("states", PluginRegistry.encodeStates(d)).apply()
        onChange?.invoke()
    }

    /** 1.0.65 — 로그아웃 시 플러그인 상태를 모두 끄고 웹 연동도 해제한다 (업로드 역호출 없음) */
    fun clearForLogout() {
        val off = PluginRegistry.all.associate { it.id to false }
        _states.value = off
        _linked.value = emptySet()
        prefs.edit()
            .putString("states", PluginRegistry.encodeStates(off))
            .putStringSet("web_linked", emptySet())
            .apply()
    }
}

/**
 * 채팅 문장에서 어떤 플러그인이 처리할 수 있는지 판별하는 순수 로직.
 * AgentEngine 이 켜 둔 플러그인 + 키 보유 상태로 실제 실행할 플러그인을 고른다.
 */
object PluginRouter {

    private val weatherWords = listOf("날씨", "기온", "우산", "미세먼지", "강수", "더워", "추워", "맑아", "비 와", "비와", "눈 와")
    private val contactsWords = listOf("연락처", "전화번호", "번호 알려", "번호 찾", "누구 번호", "저장된 번호")
    private val locationWords = listOf("내 위치", "현재 위치", "지금 위치", "어디야", "어디 있", "내가 어디")
    private val clipboardWords = listOf("클립보드", "복사한", "복사해 둔")
    private val githubWords = listOf("github", "깃허브", "깃헙", "저장소", "레포", "repository", "repo", "이슈", "pull request", "커밋", "commit", "파일 수정")
    private val notionWords = listOf("노션", "notion")
    private val canvaWords = listOf("캔바", "canva")
    private val googleWords = listOf("구글 독스", "구글독스", "구글 닥스", "google docs", "docs.google", "구글 문서", "구글 드라이브", "google drive", "드라이브", "구글 시트", "구글 슬라이드")
    private val gmailWords = listOf("메일", "지메일", "gmail", "받은편지")
    private val slackWords = listOf("슬랙", "slack")
    private val discordWords = listOf("디스코드", "discord")
    private val webSearchWords = listOf("검색", "찾아줘", "찾아봐", "조사", "알아봐", "뉴스", "최신", "실시간", "웹에서", "인터넷", "기사", "순위", "비교")
    private val calendarWords = listOf("일정", "캘린더", "스케줄")
    private val alarmWords = listOf("알람", "타이머", "알려줘 시간", "몇 시에 깨워")
    private val docxWords = listOf("docx", "워드 문서", "워드로", "문서 파일", "문서로 만들어", ".docx")
    private val screenWords = listOf("열어", "틀어", "눌러", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "스크롤", "재생", "앱 실행", "들어가")
    private val agnesWords = listOf("동영상 만들어", "영상 만들어", "동영상 생성", "영상 생성", "영상 만들")
    private val webhookWords = listOf("웹훅", "webhook")

    private fun has(t: String, words: List<String>) = words.any { t.contains(it) }

    /** 문장에 해당하는 플러그인 id 들 (우선순위 순) — 외부 커넥터가 내장 기능보다 먼저 온다 */
    fun route(goal: String): List<String> {
        val t = goal.lowercase().trim()
        if (t.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        if (has(t, githubWords)) out += "github"
        if (has(t, notionWords)) out += "notion"
        if (has(t, canvaWords)) out += "canva"
        if (has(t, googleWords)) {
            out += when {
                t.contains("드라이브") || t.contains("drive") -> "google_drive"
                t.contains("시트") || t.contains("스프레드") -> "google_sheets"
                t.contains("슬라이드") -> "google_slides"
                else -> "google_docs"
            }
        }
        if (has(t, gmailWords)) out += "gmail"
        if (has(t, slackWords)) out += "slack"
        if (has(t, discordWords)) out += "discord"
        if (has(t, webhookWords)) out += "webhook"
        if (has(t, weatherWords)) out += "weather"
        if (has(t, contactsWords)) out += "contacts"
        if (has(t, locationWords)) out += "contacts"
        if (has(t, clipboardWords)) out += "contacts"
        if (has(t, agnesWords)) out += "agnes_media"
        if (has(t, calendarWords)) out += "calendar"
        if (has(t, alarmWords)) out += "alarm"
        if (has(t, docxWords)) out += "docx"
        if (has(t, screenWords)) out += "screen_agent"
        if (has(t, webSearchWords)) out += "web_search"
        return out.distinct()
    }

    /** 켜져 있고 키 조건도 만족하는 플러그인만 남긴다. */
    fun activeRoute(goal: String, states: Map<String, Boolean>, hasKey: (String) -> Boolean): List<String> =
        route(goal).filter { id ->
            val d = PluginRegistry.byId(id) ?: return@filter false
            PluginRegistry.isUsable(d, states, hasKey)
        }

    /** 채팅 시스템 프롬프트에 넣는 사용 가능 플러그인 안내 */
    fun promptSection(defs: List<PluginDef>): String {
        if (defs.isEmpty()) return ""
        return "# 켜진 플러그인 (외부 서비스 연동 · 내장 기능)\n" + defs.joinToString("\n") { d ->
            val how = if (d.group == PluginGroup.EXTENDED) " [${d.connection.label}${if (d.url.isNotBlank()) " · ${d.url}" else ""}]" else ""
            "- ${d.name}$how: ${d.description}"
        } +
            "\n필요한 자료(날씨·GitHub·노션 등)는 아래 '플러그인 자료'에 실제 데이터가 들어 있으면 그것을 근거로 답한다. " +
            "외부 서비스는 도구(github_edit·notion_append·slack_send·discord_send·gmail_send 등)로 바로 편집하거나, " +
            "canva_open_edit·docs_open_edit·open_service{service} 로 해당 앱·웹을 직접 열어 화면을 조작해 편집·실행한다."
    }

    /** 같은 문장에서 세부 동작(플러그인 내부 도구)을 고른다: 날씨/연락처/위치/클립보드/GitHub/노션/슬랙/디스코드/캔바/구글 */
    fun toolOf(goal: String): String? {
        val t = goal.lowercase().trim()
        return when {
            has(t, weatherWords) -> "weather"
            has(t, contactsWords) -> "contacts"
            has(t, locationWords) -> "location"
            has(t, clipboardWords) -> "clipboard"
            has(t, githubWords) -> "github"
            has(t, notionWords) -> "notion"
            has(t, slackWords) -> "slack"
            has(t, discordWords) -> "discord"
            has(t, canvaWords) -> "canva"
            has(t, googleWords) -> "google_docs"
            has(t, gmailWords) -> "gmail"
            else -> null
        }
    }
}
