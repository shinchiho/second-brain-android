package com.secondbrain.app.classifier

data class ClassifyResult(
    val category: String,
    val tags: List<String>,
    val isTodo: Boolean,
    val title: String,
    val summary: String
)

object RuleClassifier {
    private val urlTitleRegex = Regex("""https?://([^\s/]+)""")

    fun classify(rawText: String, sourceUrl: String? = null, sharedTitle: String? = null): ClassifyResult {
        val text = rawText.trim()
        val lower = (text + " " + (sourceUrl ?: "") + " " + (sharedTitle ?: "")).lowercase()
        val tags = mutableSetOf<String>()

        val category = when {
            containsAny(lower, "map.naver", "naver.me", "kko.to", "place.naver", "maps.google", "맛집", "카페", "식당", "역 ", "주차", "주소", "호텔", "펜션", "병원", "약국") -> {
                if (lower.contains("naver") || lower.contains("kko")) tags.add("지도")
                if (containsAny(lower, "맛집", "카페", "식당")) tags.add("식당/카페")
                "장소"
            }
            containsAny(lower, "coupang", "smartstore", "musinsa", "11st", "gmarket", "kurly", "구매", "가격", "배송", "할인", "특가", "원 ", "최저가") -> {
                if (lower.contains("coupang")) tags.add("쿠팡")
                if (lower.contains("smartstore")) tags.add("스마트스토어")
                "쇼핑"
            }
            containsAny(lower, "해야", "하기", "마감", "까지", "제출", "예약", "입금", "연락", "신청", "체크", "확인하", "보내기", "준비") -> {
                tags.add("체크")
                "할 일"
            }
            containsAny(lower, "아이디어", "기획", "컨셉", "수익", "마케팅", "자동화", "앱 ", "웹앱", "사업", "제목", "만들") -> {
                tags.add("기획")
                "아이디어"
            }
            containsAny(lower, "계좌", "비밀번호", "사업자", "계약", "영수증", "세금", "보험", "주민", "승단", "심사", "공지", "서류", "pdf") -> {
                tags.add("중요정보")
                "문서/정보"
            }
            containsAny(lower, "youtube.com", "youtu.be", "blog.naver", "brunch", "tistory", "news", "기사", "칼럼", "정리", "가이드", "http://", "https://") -> {
                if (lower.contains("youtu")) tags.add("유튜브")
                if (lower.contains("blog.naver")) tags.add("블로그")
                "읽을거리"
            }
            containsAny(lower, "도장", "수련", "합기도", "지아", "유라", "집", "오늘", "밥", "운동") -> {
                if (containsAny(lower, "도장", "수련", "합기도")) tags.add("도장")
                "일상"
            }
            else -> "미분류"
        }

        if (tags.isEmpty()) {
            urlTitleRegex.find(sourceUrl ?: text)?.groupValues?.getOrNull(1)?.let { host ->
                tags.add(host.removePrefix("www.").substringBefore("."))
            }
        }

        val isTodo = category == "할 일"
        val cleanFirstLine = text.lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val computedTitle = (sharedTitle?.takeIf { it.isNotBlank() } ?: cleanFirstLine).take(42).ifBlank { "메모" }
        val computedSummary = text.replace("\n", " ").trim().take(90)

        return ClassifyResult(
            category = category,
            tags = tags.take(3),
            isTodo = isTodo,
            title = computedTitle,
            summary = computedSummary
        )
    }

    private fun containsAny(target: String, vararg keywords: String): Boolean =
        keywords.any { target.contains(it) }
}
