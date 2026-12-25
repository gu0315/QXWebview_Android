package com.jd.plugins

import cn.com.heaton.blelibrary.ble.BleStates
import org.junit.Assert.*
import org.junit.Test

class BleConnectRetryTest {
    private fun attemptsFor(errorCode: Int): Int {
        var attempt = 1
        while (canRetryBleConnect(attempt, errorCode)) attempt++
        return attempt
    }

    @Test fun fastGattFailuresAreTriedFourTimes() {
        assertEquals(4, attemptsFor(BleStates.ConnectFailed))
        assertEquals(4, attemptsFor(BleStates.ConnectError))
    }

    @Test fun otherFailuresKeepSingleRetry() {
        for (code in listOf(BleStates.ConnectTimeOut, BleStates.ConnectException, BleStates.ConnectedAlready)) {
            assertEquals(2, attemptsFor(code))
        }
    }
}
