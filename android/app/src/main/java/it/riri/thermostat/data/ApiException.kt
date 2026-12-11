package it.riri.thermostat.data

enum class ApiErrorKind { NOT_CONFIGURED, UNREACHABLE, UNAUTHORIZED, SERVER, UNKNOWN }

/** The only failure type the repository returns inside `Result.failure`. */
class ApiException(
    val kind: ApiErrorKind,
    val detail: String? = null,
    cause: Throwable? = null,
) : Exception(detail ?: kind.name, cause)
