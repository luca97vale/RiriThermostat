package it.riri.thermostat.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerUrlTest {
    @Test fun addsSchemeAndPath() = assertEquals("http://192.168.1.10:8000/graphql", normalizeServerUrl("192.168.1.10:8000"))

    @Test fun trimsTrailingSlash() = assertEquals("http://pi.local:8000/graphql", normalizeServerUrl(" http://pi.local:8000/ "))

    @Test fun keepsExistingPath() = assertEquals("https://x.example/graphql", normalizeServerUrl("https://x.example/graphql"))

    @Test fun blankIsNull() = assertNull(normalizeServerUrl("  "))
}
