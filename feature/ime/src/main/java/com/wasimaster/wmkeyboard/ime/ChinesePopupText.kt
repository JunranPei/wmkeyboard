package com.wasimaster.wmkeyboard.ime

/** An explicitly selected capital is text, rather than another Pinyin keystroke. */
internal fun literalChinesePopupText(language: String, conversion: Boolean, text: String): Boolean =
    language == "zh" && conversion && text.length == 1 && text[0] in 'A'..'Z'
