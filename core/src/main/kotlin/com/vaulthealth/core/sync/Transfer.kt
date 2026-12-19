package com.vaulthealth.core.sync

import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class Transfer(
    val key: String,
    val at: String,
    val bytes: Long,
    val outcome: String,
    val error: String? = null,
) {
    val path get() = key.substringBeforeLast(':')
}

object Receiver {
    fun validBase(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.port != 0 && uri.port <= 65535 &&
            uri.normalize() == uri && ".." !in uri.rawPath.split('/') &&
            '%' !in uri.rawAuthority && '%' !in uri.rawPath
    }.getOrDefault(false)

    fun validToken(token: String) = token.isNotEmpty() && token.all { it.code in 33..126 }

    fun matches(body: String): Boolean? = runCatching {
        val value = (Json.parseToJsonElement(body) as? JsonObject)?.get("match")
        when (value) {
            JsonPrimitive(true) -> true
            JsonPrimitive(false) -> false
            else -> null
        }
    }.getOrNull()

    fun error(code: Int): String = when (code) {
        401, 403 -> "Check the upload token (HTTP $code)"
        409 -> "A different file already uses that name (HTTP 409)"
        413 -> "File too large for receiver (HTTP 413)"
        422 -> "Receiver rejected the checksum (HTTP 422)"
        in 300..399 -> "Redirect blocked. Use the final HTTPS address"
        else -> "Receiver returned HTTP $code"
    }
}
