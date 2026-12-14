package com.skipflow.app.accessibility

/**
 * 短剧片尾检测（与广告检测分离）。
 *
 * 只回答「这是不是片尾待续播画面」，不做广告判据、不做动作。
 * 优先级仍是整个内置检测里最高的：片尾识别通过后，调用方直接执行续播，
 * 不再继续走广告检测。
 */
object EndCardRules {

    /** 片尾提示关键词 */
    private val END_CARD_KEYWORDS = listOf(
        "待续播", "下一集", "即将播放", "精彩继续",
        "下集预告", "更多好剧", "继续观看", "自动播放",
    )

    /** 片尾提示 */
    fun hasEndCard(text: String): Boolean = END_CARD_KEYWORDS.any { text.contains(it) }

    /**
     * 片尾待续播（最高优先级，但排除列表页）。
     *
     * 返回 null 表示不是片尾；调用方接着做正剧保护与广告检测。
     */
    fun match(pageText: String): DramaAction? {
        if (hasEndCard(pageText) && !PageSignals.isListingPage(pageText)) {
            return DramaAction(
                DramaActionType.SWIPE_UP,
                null,
                DramaRules.REASON_END_CARD,
                immediate = true,
            )
        }
        return null
    }
}
