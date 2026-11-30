package com.elymbot.android.plugins.qq

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal val QQ_ID_PATTERN = Regex("[0-9]{1,20}")

/** Reads a JSON string or integer without numeric conversion or precision loss. */
internal fun JsonElement?.qqIdOrNull(): String? = (this as? JsonPrimitive)
    ?.contentOrNull
    ?.takeIf(QQ_ID_PATTERN::matches)
