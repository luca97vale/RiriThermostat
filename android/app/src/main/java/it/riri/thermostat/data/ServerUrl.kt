package it.riri.thermostat.data

/**
 * Turns what the user typed ("192.168.1.10:8000", "http://pi.local:8000/") into the GraphQL endpoint
 * ("http://192.168.1.10:8000/graphql"). Returns null when the input is blank.
 */
fun normalizeServerUrl(input: String): String? {
    var url = input.trim()
    if (url.isEmpty()) return null
    if (!url.contains("://")) url = "http://$url"
    url = url.trimEnd('/')
    if (!url.endsWith("/graphql", ignoreCase = true)) url += "/graphql"
    return url
}
