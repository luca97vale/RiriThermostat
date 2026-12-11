package it.riri.thermostat.ui.common

import it.riri.thermostat.data.ApiException

/** Load state of one remote section of a screen. */
sealed interface Loadable<out T> {
    data object Loading : Loadable<Nothing>
    data class Error(val error: ApiException) : Loadable<Nothing>
    data class Data<T>(val value: T) : Loadable<T>
}

fun <T> Loadable<T>.dataOrNull(): T? = (this as? Loadable.Data<T>)?.value
