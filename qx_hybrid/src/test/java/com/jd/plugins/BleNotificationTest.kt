package com.jd.plugins

import android.Manifest
import org.junit.Assert.*
import org.junit.Test

class BleNotificationTest {
    @Test fun connectPermissionFollowsAndroidApiLevel() {
        for (sdk in listOf(21, 29, 30)) {
            assertEquals(Manifest.permission.BLUETOOTH, bleConnectPermission(sdk))
        }
        for (sdk in listOf(31, 33, 36)) {
            assertEquals(Manifest.permission.BLUETOOTH_CONNECT, bleConnectPermission(sdk))
        }
    }

    @Test fun failureThenSuccessOnlyCompletesOnce() {
        val writes = BleNotificationWrites<Any>()
        val results = mutableListOf<Int>()
        val descriptor = Any()
        val request = writes.begin("pile", descriptor) { results.add(it) }!!
        writes.failed("pile", 133)
        writes.succeeded("pile", descriptor)
        request.finish(-1)
        assertEquals(listOf(133), results)
    }

    @Test fun onlyMatchingDescriptorCompletesPendingWrite() {
        val writes = BleNotificationWrites<Any>()
        val results = mutableListOf<Int>()
        val descriptor = Any()
        val request = writes.begin("pile", descriptor) { results.add(it) }!!
        assertNull(writes.begin("pile", Any()) { fail() })
        writes.succeeded("other", descriptor)
        writes.succeeded("pile", Any())
        assertTrue(results.isEmpty())
        writes.succeeded("pile", descriptor)
        request.finish(-1)
        assertEquals(listOf(0), results)
    }

    @Test fun staleTimeoutCannotCompleteANewWrite() {
        val writes = BleNotificationWrites<Any>()
        val results = mutableListOf<Int>()
        val oldDescriptor = Any()
        val previous = writes.begin("pile", oldDescriptor) { results.add(it) }!!
        previous.timeout(-1)
        writes.failed("pile", -5) // 断开旧连接
        val descriptor = Any()
        writes.begin("pile", descriptor) { results.add(it) }
        previous.timeout(-1)
        writes.succeeded("pile", oldDescriptor)
        assertEquals(listOf(-1), results)
        writes.succeeded("pile", descriptor)
        assertEquals(listOf(-1, 0), results)
    }

    @Test fun lateGattResultAfterTimeoutCannotSettleRetry() {
        for (success in listOf(true, false)) {
            val writes = BleNotificationWrites<Any>()
            val descriptor = Any()
            val results = mutableListOf<Int>()
            val first = writes.begin("pile", descriptor) { results.add(it) }!!
            first.timeout(-1)
            assertNull("Old GATT write is unresolved", writes.begin("pile", descriptor) { fail() })
            if (success) writes.succeeded("pile", descriptor) else writes.failed("pile", 133)
            assertEquals(listOf(-1), results)
            assertNotNull(writes.begin("pile", descriptor) { results.add(it) })
            writes.succeeded("pile", descriptor)
            assertEquals(listOf(-1, 0), results)
        }
    }
}
