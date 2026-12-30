package dev.utap

import dev.utap.data.AppIdentityResolver
import dev.utap.data.CaptureConfig
import dev.utap.data.Packet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TargetFilteringAndIdentityTest {
    private fun packet(id: Long, pkg: String, uid: Int?): Packet = Packet(
        id = id,
        app = pkg.ifBlank { "未知应用" },
        host = "example.test",
        path = "/",
        method = "GET",
        bytes = 10,
        pid = 100 + id.toInt(),
        request = "",
        uid = uid,
        packageName = pkg,
    )

    @Test fun packetsForTargetMatchesByPackageOrTargetUid() {
        val shared = packet(1, "com.example.shared", 10123)
        val unresolved = packet(2, "", 10123)
        val noUid = packet(3, "com.example.target", null)
        val other = packet(4, "com.example.other", 10456)
        val all = listOf(shared, unresolved, noUid, other)

        assertEquals(all, UiState(config = CaptureConfig()).packetsForTarget(all))
        val targeted = UiState(
            config = CaptureConfig(targetPackage = "com.example.target"),
            targetUid = 10123,
        )
        assertEquals(listOf(shared, unresolved, noUid), targeted.packetsForTarget(all))
    }

    @Test fun selectInventoryPackageAllowsSystemUidsAndSkipsKernelThreads() {
        assertNull(AppIdentityResolver.selectInventoryPackage(0, "swapper", emptyList()))
        assertNull(AppIdentityResolver.selectInventoryPackage(999, "daemon", emptyList()))
        assertEquals(
            "com.android.settings",
            AppIdentityResolver.selectInventoryPackage(
                1000,
                "com.android.settings:remote",
                listOf("android", "com.android.settings"),
            ),
        )
        assertEquals(
            "android",
            AppIdentityResolver.selectInventoryPackage(1000, "system_server", listOf("android")),
        )
        assertEquals(
            "com.example.app",
            AppIdentityResolver.selectInventoryPackage(10200, "com.example.app:push", emptyList()),
        )
        assertNull(AppIdentityResolver.selectInventoryPackage(1000, "system_server", emptyList()))
    }

    @Test fun resolvePacketPackagePrefersTargetForSharedUidAndRestrictedPackageManager() {
        val sibling = AppIdentityResolver.Identity(10, 10123, "com.example.sibling", "Sibling")
        assertEquals(
            "com.example.target",
            AppIdentityResolver.resolvePacketPackage(
                packetUid = 10123,
                processIdentity = sibling,
                uidPackages = listOf("com.example.sibling", "com.example.target"),
                preferredPackage = "com.example.target",
                preferredUid = 10123,
            ),
        )
        assertEquals(
            "com.example.target",
            AppIdentityResolver.resolvePacketPackage(
                packetUid = 10123,
                processIdentity = null,
                uidPackages = emptyList(),
                preferredPackage = "com.example.target",
                preferredUid = 10123,
            ),
        )
        assertEquals(
            "com.example.other",
            AppIdentityResolver.resolvePacketPackage(
                packetUid = 10456,
                processIdentity = AppIdentityResolver.Identity(11, 10456, "com.example.other", "Other"),
                uidPackages = listOf("com.example.other"),
                preferredPackage = "com.example.target",
                preferredUid = 10123,
            ),
        )
    }
}
