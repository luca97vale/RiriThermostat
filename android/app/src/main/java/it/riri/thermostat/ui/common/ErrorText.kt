package it.riri.thermostat.ui.common

import android.content.Context
import it.riri.thermostat.R
import it.riri.thermostat.data.ApiErrorKind
import it.riri.thermostat.data.ApiException

fun Throwable.toApiException(): ApiException =
    this as? ApiException ?: ApiException(ApiErrorKind.UNKNOWN, message, this)

fun errorMessage(context: Context, error: ApiException): String = when (error.kind) {
    ApiErrorKind.NOT_CONFIGURED -> context.getString(R.string.error_not_configured)
    ApiErrorKind.UNREACHABLE -> context.getString(R.string.error_unreachable)
    ApiErrorKind.UNAUTHORIZED -> context.getString(R.string.error_unauthorized)
    ApiErrorKind.SERVER -> context.getString(R.string.error_server, error.detail.orEmpty())
    ApiErrorKind.UNKNOWN -> context.getString(R.string.error_unknown)
}
