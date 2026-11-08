package com.example.rmssdwatch.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateBackendUrlTest {
    @Test
    fun acceptsOnlyNumericRfc1918HttpAddresses() {
        assertTrue(PrivateBackendUrl.isAllowed("http://10.0.0.2:8000"))
        assertTrue(PrivateBackendUrl.isAllowed("http://172.16.4.9"))
        assertTrue(PrivateBackendUrl.isAllowed("http://172.31.255.254/"))
        assertTrue(PrivateBackendUrl.isAllowed("http://192.168.1.20:8000"))

        assertFalse(PrivateBackendUrl.isAllowed("https://192.168.1.20:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://example.com:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://8.8.8.8:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://127.0.0.1:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://169.254.1.2:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://172.32.0.1:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://192.168.1.999:8000"))
    }

    @Test
    fun rejectsCredentialsPathsQueriesFragmentsAndMalformedPorts() {
        assertFalse(PrivateBackendUrl.isAllowed("http://user:pass@192.168.1.20:8000"))
        assertFalse(PrivateBackendUrl.isAllowed("http://192.168.1.20:8000/api"))
        assertFalse(PrivateBackendUrl.isAllowed("http://192.168.1.20:8000?x=1"))
        assertFalse(PrivateBackendUrl.isAllowed("http://192.168.1.20:8000/#fragment"))
        assertFalse(PrivateBackendUrl.isAllowed("http://192.168.1.20:bad"))
        assertFalse(PrivateBackendUrl.isAllowed(""))
    }
}
