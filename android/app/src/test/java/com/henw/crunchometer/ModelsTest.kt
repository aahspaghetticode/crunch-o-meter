package com.henw.crunchometer

import com.henw.crunchometer.data.ApiClient
import com.henw.crunchometer.data.Donations
import com.henw.crunchometer.data.Summary
import com.henw.crunchometer.ui.components.formatBytes
import com.henw.crunchometer.ui.components.formatDuration
import com.henw.crunchometer.widget.toSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sample_summary.json is written by the server's test suite
 * (server/tests/test_api.py::test_write_sample_for_android), so this test breaks
 * if the server's JSON and the Kotlin models drift apart.
 */
class ModelsTest {
    private fun sample(): Summary {
        val text = javaClass.classLoader!!.getResource("sample_summary.json")!!.readText()
        return ApiClient.json.decodeFromString(Summary.serializer(), text)
    }

    @Test
    fun decodesServerResponse() {
        val s = sample()
        assertTrue(s.boinc.ok && s.gridcoin.ok && s.system.ok && s.lact.ok)

        val boinc = requireData(s.boinc.data)
        val running = boinc.active.first()
        assertEquals("running", running.status)
        assertEquals(42.315, running.progressPercent, 0.001)
        assertEquals(3, boinc.completed.size)
        assertEquals(1, boinc.counts.errors)

        val grc = requireData(s.gridcoin.data)
        assertEquals("wallet", grc.source)
        assertEquals(187.43, grc.magnitude!!, 0.001)
        val wallet = requireData(grc.wallet)
        assertEquals(1234.5678, wallet.balance!!, 0.0001)
        assertEquals(42.1875, wallet.pendingResearchReward!!, 0.0001)
        val earnings = requireData(grc.earnings)
        assertEquals(1.0, earnings.perHour, 0.05)
        assertEquals(earnings.perHour * 24, earnings.perDay, 0.01)

        val lact = requireData(s.lact.data)
        assertEquals("NVIDIA GeForce RTX 4090", lact.gpus.single().name)
        assertEquals("power_cap", lact.gpus.single().settings.first().key)

        val sys = requireData(s.system.data)
        assertTrue(sys.cpu.perCore.isNotEmpty())
        val gpu = sys.gpus.single()
        assertEquals("amd", gpu.vendor)
        assertEquals("AMD Radeon RX 7900 XT/7900 XTX/7900 GRE/7900M", gpu.name)
        assertEquals(61.0, gpu.tempC!!, 0.001)
        assertEquals(78.5, gpu.hotspotTempC!!, 0.001)
        assertEquals(2500.0, gpu.maxCoreClockMhz!!, 0.001)
        assertEquals(97.0, sys.history.gpu.single().last(), 0.001)

        assertTrue(s.power.ok)
        val power = requireData(s.power.data)
        assertEquals("sensors", power.source)
        assertEquals("load", power.cpuSource)
        assertEquals(301.2, power.gpuW, 0.001)
        assertEquals(30.0, power.otherW, 0.001)
        assertEquals(350.0, requireData(power.average).watts, 50.0)
        assertEquals(power.average!!.watts, power.billingWatts, 0.0)
    }

    @Test
    fun olderServerHasNoPower() {
        val s = ApiClient.json.decodeFromString(Summary.serializer(), """{"version":"1.1.0"}""")
        assertFalse(s.power.ok)
        assertNull(s.power.data)
    }

    @Test
    fun widgetSnapshot() {
        val w = sample().toSnapshot(nowMs = 1L)
        assertEquals(1, w.running)
        assertEquals(1, w.queued)
        assertEquals("Einstein@Home", w.topProject)
        assertEquals(42.315, w.topProgress!!, 0.001)
        assertEquals(187.43, w.magnitude!!, 0.001)
        assertFalse(w.magnitudeIsEstimate)
        assertNull(w.machine)
        assertEquals("rig", sample().toSnapshot(nowMs = 1L, machine = "rig").machine)
    }

    @Test
    fun toleratesMissingAndExtraFields() {
        val s = ApiClient.json.decodeFromString(
            Summary.serializer(),
            """{"version":"9","new_field":1,"boinc":{"ok":true,"data":{"active":[{"name":"x","progress_percent":null}]}}}""",
        )
        assertEquals(0.0, s.boinc.data!!.active.single().progressPercent, 0.0)
        assertFalse(s.lact.ok)
    }

    @Test
    fun devCode() {
        assertTrue(Donations.isDevCode("stfu-bro"))
        assertTrue(Donations.isDevCode("  STFU-bro "))
        assertFalse(Donations.isDevCode("stfu bro"))
    }

    @Test
    fun formatting() {
        assertEquals("—", formatDuration(null))
        assertEquals("45s", formatDuration(45.0))
        assertEquals("21m 40s", formatDuration(1300.2))
        assertEquals("2h 5m", formatDuration(7500.0))
        assertEquals("1d 3h", formatDuration(97_200.0))
        assertEquals("1.5 GiB", formatBytes(1_610_612_736))
    }

    private fun <T : Any> requireData(value: T?): T {
        assertNotNull("section data missing", value)
        return value!!
    }
}
