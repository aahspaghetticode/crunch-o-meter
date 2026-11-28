package com.henw.crunchometer

import com.henw.crunchometer.data.AppSettings
import com.henw.crunchometer.data.BoincData
import com.henw.crunchometer.data.Earnings
import com.henw.crunchometer.data.Energy
import com.henw.crunchometer.data.Facility
import com.henw.crunchometer.data.GridcoinData
import com.henw.crunchometer.data.PowerAverage
import com.henw.crunchometer.data.PowerData
import com.henw.crunchometer.data.Project
import com.henw.crunchometer.data.ProjectMagnitude
import com.henw.crunchometer.data.Section
import com.henw.crunchometer.data.Server
import com.henw.crunchometer.data.Summary
import com.henw.crunchometer.data.WalletInfo
import com.henw.crunchometer.ui.components.formatMoney
import com.henw.crunchometer.ui.components.formatPrice
import com.henw.crunchometer.ui.components.plainNumber
import com.henw.crunchometer.ui.screens.parseAmount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnergyTest {
    private val einstein = "https://einsteinathome.org/"
    private val wcg = "https://www.worldcommunitygrid.org/"

    private fun machine(
        watts: Double? = null,
        avg: Double? = null,
        projects: List<Project> = emptyList(),
        grcPerDay: Double? = null,
        cpid: String? = null,
        factors: Map<String, Double> = emptyMap(),
        walletUp: Boolean = grcPerDay != null,
    ) = Summary(
        boinc = Section(ok = true, data = BoincData(projects = projects)),
        gridcoin = Section(ok = true, data = GridcoinData(
            cpid = cpid,
            earnings = grcPerDay?.let { Earnings(perDay = it) },
            wallet = if (walletUp) WalletInfo(balance = 1.0) else null,
            perProject = factors.map { (url, f) -> ProjectMagnitude(url = url, magPerRac = f) },
        )),
        power = if (watts == null) Section() else
            Section(ok = true, data = PowerData(watts = watts, average = avg?.let { PowerAverage(it, 24.0) })),
    )

    private fun project(url: String, account: Double, host: Double) = Project(url = url, userRac = account, hostRac = host)

    @Test
    fun costAndEarningsPerFacility() {
        val garage = Facility(id = "g", name = "Garage", ratePerKwh = 0.20)
        val settings = AppSettings(
            servers = listOf(Server(id = "a", facilityId = "g"), Server(id = "b", facilityId = "g"), Server(id = "c")),
            facilities = listOf(garage),
            grcPrice = 0.01,
        )
        val summaries = mapOf(
            // Wallet runs on a; account RAC 10,000 on Einstein, of which a does 6,000 and b 2,000.
            "a" to machine(watts = 300.0, avg = 250.0, projects = listOf(project(einstein, 10_000.0, 6_000.0)),
                grcPerDay = 40.0, cpid = "x"),
            "b" to machine(watts = 150.0, projects = listOf(project(einstein, 10_000.0, 2_000.0))),
            "c" to machine(watts = 100.0, projects = listOf(project(einstein, 10_000.0, 1_000.0))),
        )
        val (g, rest) = Energy.reports(settings, summaries)
        assertEquals(garage, g.facility)
        assertEquals(listOf("a", "b"), g.serverIds)
        assertEquals(2, g.metered)
        assertEquals(400.0, g.watts!!, 1e-9)  // a's 24 h average + b's reading now
        assertEquals(450.0, g.wattsNow!!, 1e-9)
        assertEquals(9.6, g.kwhPerDay!!, 1e-9)
        assertEquals(1.92, g.costPerDay!!, 1e-9)
        assertEquals(0.8, g.racShare!!, 1e-9)
        assertEquals(32.0, g.grcPerDay!!, 1e-9)
        assertEquals(0.06, g.costPerGrc!!, 1e-9)
        assertEquals(0.32, g.valuePerDay!!, 1e-9)
        assertEquals(-1.6, g.netPerDay!!, 1e-9)

        // The machine in no facility: power and earnings, but no rate to cost it with.
        assertNull(rest.facility)
        assertEquals(listOf("c"), rest.serverIds)
        assertEquals(4.0, rest.grcPerDay!!, 1e-9)
        assertNull(rest.costPerDay)
    }

    @Test
    fun emptyFacilityStillListedAndNoUnassignedGroup() {
        val settings = AppSettings(
            servers = listOf(Server(id = "a", facilityId = "home")),
            facilities = listOf(Facility(id = "home", ratePerKwh = 0.1), Facility(id = "empty")),
        )
        val reports = Energy.reports(settings, emptyMap())
        assertEquals(listOf("home", "empty"), reports.map { it.facility?.id })
        assertEquals(0, reports[0].metered)
        assertNull(reports[0].watts)
        assertNull(reports[0].grcPerDay)
    }

    @Test
    fun deletedFacilityMeansNoFacility() {
        val settings = AppSettings(servers = listOf(Server(id = "a", facilityId = "gone")))
        assertNull(Energy.reports(settings, emptyMap()).single().facility)
    }

    @Test
    fun sharesAreProjectByProject() {
        val shares = Energy.racShares(mapOf(
            "a" to machine(projects = listOf(project(einstein, 8_000.0, 8_000.0), project(wcg, 2_000.0, 0.0))),
            "b" to machine(projects = listOf(project(wcg, 2_000.0, 1_000.0))),
        ))
        // 10,000 account RAC in all; the other 1,000 WCG comes from a host not in the app.
        assertEquals(0.8, shares.getValue("a"), 1e-9)
        assertEquals(0.1, shares.getValue("b"), 1e-9)
    }

    @Test
    fun magnitudeFactorsWeightTheShares() {
        // A point of WCG RAC is worth 4x one of Einstein's here.
        val factors = mapOf(einstein to 0.001, wcg to 0.004)
        val shares = Energy.racShares(mapOf(
            "a" to machine(projects = listOf(project(einstein, 8_000.0, 8_000.0)), factors = factors),
            "b" to machine(projects = listOf(project("https://www.worldcommunitygrid.org", 2_000.0, 2_000.0))),
        ))
        assertEquals(0.5, shares.getValue("a"), 1e-9)
        assertEquals(0.5, shares.getValue("b"), 1e-9)
    }

    @Test
    fun hostRacNeverCountsAboveTheAccount() {
        val shares = Energy.racShares(mapOf("a" to machine(projects = listOf(project(einstein, 100.0, 150.0)))))
        assertEquals(1.0, shares.getValue("a"), 1e-9)
    }

    @Test
    fun oneWalletCountedOnce() {
        val two = mapOf("a" to machine(grcPerDay = 10.0, cpid = "x"), "b" to machine(grcPerDay = 10.0, cpid = "x"))
        assertEquals(10.0, Energy.walletGrcPerDay(two)!!, 1e-9)
        val distinct = two + ("c" to machine(grcPerDay = 5.0, cpid = "y"))
        assertEquals(15.0, Energy.walletGrcPerDay(distinct)!!, 1e-9)
        assertNull(Energy.walletGrcPerDay(mapOf("a" to machine())))
    }

    @Test
    fun walletThatStoppedDoesNotCount() {
        // b's wallet moved to a; b's server still has a day of old samples.
        val moved = mapOf("a" to machine(grcPerDay = 10.0, cpid = "x"), "b" to machine(grcPerDay = 9.0, walletUp = false))
        assertEquals(10.0, Energy.walletGrcPerDay(moved)!!, 1e-9)
    }

    @Test
    fun moneyAndAmounts() {
        assertEquals("$1.92", formatMoney(1.9249, "$"))
        assertEquals("-$1.60", formatMoney(-1.6, "$"))
        assertEquals("€0.00", formatMoney(-0.001, "€"))
        assertEquals("$0.15", formatPrice(0.15, "$"))
        assertEquals("$0.0045", formatPrice(0.0045, "$"))
        assertEquals("$0.1754", formatPrice(0.175431, "$"))
        assertEquals("—", formatPrice(null, "$"))
        assertEquals("0.0008", plainNumber(0.0008))
        assertEquals("2", plainNumber(2.0))
        assertEquals(0.15, parseAmount(" 0,15 ")!!, 1e-12)
        assertNull(parseAmount("-1"))
        assertNull(parseAmount("abc"))
    }
}
