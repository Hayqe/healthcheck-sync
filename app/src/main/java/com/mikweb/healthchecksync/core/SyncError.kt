package com.mikweb.healthchecksync.core

/** Stable error codes; the UI turns them into plain-language text (strings.xml, EN/DE/IT). */
enum class SyncErrorCode {
    NOT_PAIRED, SOURCE_UNAVAILABLE, NO_PERMISSION, NETWORK, TLS, UNAUTHORIZED, DISABLED,
    TOO_LARGE, RATE_LIMITED, SERVER, BAD_PAYLOAD, UNSUPPORTED_VERSION, UNSAFE_URL, NO_NETWORK_POLICY, OTHER;

    /** Worth retrying later without user action. */
    val transient: Boolean
        get() = this == NETWORK || this == RATE_LIMITED || this == SERVER || this == TOO_LARGE
}

class SyncException(val code: SyncErrorCode, val detail: String = "", cause: Throwable? = null) : Exception("$code $detail", cause)

object HttpErrors {
    /** Maps an HTTP status and the `error` field of the JSON body to a code (contract: Responses). */
    fun fromResponse(status: Int, error: String?): SyncErrorCode = when {
        status == 401 -> SyncErrorCode.UNAUTHORIZED
        status == 403 -> SyncErrorCode.DISABLED
        status == 413 || error == "too_large" -> SyncErrorCode.TOO_LARGE
        status == 429 -> SyncErrorCode.RATE_LIMITED
        status == 400 && error == "unsupported_version" -> SyncErrorCode.UNSUPPORTED_VERSION
        status == 400 -> SyncErrorCode.BAD_PAYLOAD
        status in 500..599 -> SyncErrorCode.SERVER
        else -> SyncErrorCode.OTHER
    }
}
