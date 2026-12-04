package com.elymbot.android.plugins.qq

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun JsonObject.toQqLoginAccountId(): String? {
    if (!isSuccessfulOneBotResponse()) return null
    return (this["data"] as? JsonObject)?.get("user_id").qqIdOrNull()
}

internal fun QqNapCatLoginStatus.resolveAccountId(result: QqOneBotActionResult): String? {
    if (!isLoggedIn || !coreReady) return null
    val oneBotAccountId = (result as? QqOneBotActionResult.Response)
        ?.json
        ?.toQqLoginAccountId()
        ?: return null
    val webUiAccountId = accountId
    if (webUiAccountId != null &&
        (!QQ_ID_PATTERN.matches(webUiAccountId) || webUiAccountId != oneBotAccountId)
    ) return null
    return oneBotAccountId
}

private fun JsonObject.isSuccessfulOneBotResponse(): Boolean {
    val status = (this["status"] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull
    val retcode = (this["retcode"] as? JsonPrimitive)
        ?.takeUnless(JsonPrimitive::isString)
        ?.contentOrNull
    return status == "ok" && retcode == "0"
}
