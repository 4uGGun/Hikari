package app.hikari.sora

import org.junit.Assert.assertEquals
import org.junit.Test

class SoraMemoryLimitTest {
    private val mb = 1024L * 1024

    @Test
    fun devicesFromThreeGigabytesKeepTheOldLimit() {
        assertEquals((192 * mb).toInt(), SoraRuntime.memoryLimitFor(3072 * mb))
        assertEquals((192 * mb).toInt(), SoraRuntime.memoryLimitFor(12288 * mb))
    }

    @Test
    fun smallDevicesGetLess() {
        assertEquals((128 * mb).toInt(), SoraRuntime.memoryLimitFor(2048 * mb))
        assertEquals((64 * mb).toInt(), SoraRuntime.memoryLimitFor(512 * mb))
    }

    @Test
    fun unknownMemoryKeepsTheOldLimit() {
        assertEquals((192 * mb).toInt(), SoraRuntime.memoryLimitFor(null))
        assertEquals((192 * mb).toInt(), SoraRuntime.memoryLimitFor(0))
    }
}
