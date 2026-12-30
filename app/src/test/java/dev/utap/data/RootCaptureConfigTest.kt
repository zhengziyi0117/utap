package dev.utap.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RootCaptureConfigTest {
    @Test fun clampsAndroidReleaseToBundledEcaptureBytecodes() {
        assertEquals("boringssl_a_13", RootCapture.resolveSslVersion("", "9", 28))
        assertEquals("boringssl_a_13", RootCapture.resolveSslVersion("", "10", 29))
        assertEquals("boringssl_a_13", RootCapture.resolveSslVersion("", "12", 31))
        assertEquals("boringssl_a_13", RootCapture.resolveSslVersion("", "13", 33))
        assertEquals("boringssl_a_14", RootCapture.resolveSslVersion("", "14.1", 34))
        assertEquals("boringssl_a_15", RootCapture.resolveSslVersion("", "15", 35))
        assertEquals("boringssl_a_16", RootCapture.resolveSslVersion("", "16", 36))
        assertEquals("boringssl_a_17", RootCapture.resolveSslVersion("", "17", 37))
        assertEquals("boringssl_a_17", RootCapture.resolveSslVersion("", "18", 38))
    }

    @Test fun fallsBackToSdkIntForPreviewCodenamesAndPreservesOverrides() {
        assertEquals("boringssl_a_15", RootCapture.resolveSslVersion("", "VanillaIceCream", 35))
        assertEquals("boringssl_a_13", RootCapture.resolveSslVersion("", "S", 31))
        assertEquals("boringssl_a_17", RootCapture.resolveSslVersion("", "VanillaIceCream", 0))
        assertEquals("openssl 3.0.12", RootCapture.resolveSslVersion(" openssl 3.0.12 ", "15", 35))
    }

    @Test fun resolvesDefaultTlsLibraryByApiLevelAndFallsBackOnAndroid9() {
        assertEquals(RootCapture.SYSTEM_SSL_LIBRARY, RootCapture.defaultTlsLibrary(28))
        assertEquals(RootCapture.APEX_SSL_LIBRARY, RootCapture.defaultTlsLibrary(29))
        assertEquals(RootCapture.APEX_SSL_LIBRARY, RootCapture.defaultTlsLibrary(0))

        assertEquals(
            RootCapture.SYSTEM_SSL_LIBRARY,
            RootCapture.resolveLibraryPath(RootCapture.APEX_SSL_LIBRARY, 28) { it == RootCapture.SYSTEM_SSL_LIBRARY },
        )
        assertEquals(
            RootCapture.APEX_SSL_LIBRARY,
            RootCapture.resolveLibraryPath(RootCapture.APEX_SSL_LIBRARY, 28) { true },
        )
        assertEquals(
            RootCapture.SYSTEM_SSL_LIBRARY,
            RootCapture.resolveLibraryPath("", 28) { false },
        )
        assertEquals(
            RootCapture.APEX_SSL_LIBRARY,
            RootCapture.resolveLibraryPath("", 33) { false },
        )
        assertEquals(
            "/custom/libssl.so.3",
            RootCapture.resolveLibraryPath("/custom/libssl.so.3", 28) { false },
        )
    }
}
