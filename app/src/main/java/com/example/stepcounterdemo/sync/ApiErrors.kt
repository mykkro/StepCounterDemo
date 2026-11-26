package com.example.stepcounterdemo.sync

import android.content.res.Resources
import com.example.stepcounterdemo.R

/** The one place that defines the "HTTP <code>" format used as detail, sync error code and UI input. */
fun httpErrorCode(code: Int): String = "$HTTP_PREFIX$code"

/** Stable code stored as the sync "last error": the kind name, or "HTTP <code>" for HTTP errors. */
fun apiErrorCode(kind: ApiErrorKind, detail: String): String =
    if (kind == ApiErrorKind.HTTP_ERROR) detail else kind.name

/** Localized text for a code from [apiErrorCode], or null when [code] is not a connection error code. */
fun apiErrorMessage(res: Resources, code: String): String? = when {
    code == ApiErrorKind.UNREACHABLE.name -> res.getString(R.string.sync_error_unreachable)
    code == ApiErrorKind.INVALID_URL.name -> res.getString(R.string.sync_error_invalid_url)
    code == ApiErrorKind.BAD_RESPONSE.name -> res.getString(R.string.sync_error_bad_response)
    code.startsWith(HTTP_PREFIX) -> res.getString(R.string.sync_error_http, code.removePrefix(HTTP_PREFIX).trim())
    else -> null
}
private const val HTTP_PREFIX = "HTTP "

