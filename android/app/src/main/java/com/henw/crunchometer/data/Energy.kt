package com.henw.crunchometer.data

/** One facility's electricity cost set against what its machines earn. Money is in the app's currency. */
data class FacilityReport(
    /** Null for the machines that aren't in any facility. */
    val facility: Facility?,
    val serverIds: List<String>,
    /** How many of those machines report power (older servers don't). */
    val metered: Int,
    /** Summed over the metered machines: their averages where they have one. */
    val watts: Double?,
    val wattsNow: Double?,
    val kwhPerDay: Double?,
    val costPerDay: Double?,
    /** These machines' part of your account's research, 0..1. */
    val racShare: Double?,
    val grcPerDay: Double?,
    /** What a GRC costs you in electricity here: below the GRC price means a profit. */
    val costPerGrc: Double?,
    val valuePerDay: Double?,
    val netPerDay: Double?,
)

object Energy {
    const val DAYS_PER_MONTH = 30

    fun kwhPerDay(watts: Double): Double = watts * 24 / 1000

    /**
     * GRC per day from the Gridcoin wallets among [summaries] (keyed by server id), counting
     * each CPID once in case two machines report the same wallet. Only wallets that answer
     * now count: a server keeps a day of samples after its wallet stops, and a wallet moved
     * to another machine would otherwise count twice. Null when none has a rate yet.
     */
    fun walletGrcPerDay(summaries: Map<String, Summary>): Double? {
        val perWallet = mutableMapOf<String, Double>()
        for ((id, s) in summaries) {
            val g = s.gridcoin.data ?: continue
            if (g.wallet == null) continue
            val perDay = g.earnings?.perDay ?: continue
            perWallet.putIfAbsent(g.cpid ?: id, perDay)
        }
        return if (perWallet.isEmpty()) null else perWallet.values.sum()
    }

    /**
     * Each machine's part of your account's research, 0..1: its host RAC over your account's
     * RAC, project by project. A point of RAC is worth more magnitude on some projects than
     * others, so when the server configs have a magnitude-per-RAC factor for every project,
     * RAC is weighted by it. The parts add up to less than 1 when hosts not in the app
     * (or retired ones whose RAC is still decaying) crunch for the account too.
     */
    fun racShares(summaries: Map<String, Summary>): Map<String, Double> {
        val accountRac = mutableMapOf<String, Double>()
        val factors = mutableMapOf<String, Double>()
        for (s in summaries.values) {
            // Every machine reports the account's RAC; the highest is the most recent.
            s.boinc.data?.projects?.forEach { p -> accountRac.merge(key(p.url), p.userRac, ::maxOf) }
            s.gridcoin.data?.perProject?.forEach { p -> p.magPerRac?.let { factors[key(p.url)] = it } }
        }
        accountRac.values.removeAll { it <= 0 }
        val weighted = accountRac.isNotEmpty() && accountRac.keys.all { it in factors }
        fun weight(url: String) = if (weighted) factors.getValue(url) else 1.0
        val total = accountRac.entries.sumOf { (url, rac) -> rac * weight(url) }
        if (total <= 0) return emptyMap()
        return summaries.filterValues { it.boinc.data != null }.mapValues { (_, s) ->
            s.boinc.data!!.projects.sumOf { p ->
                val url = key(p.url)
                val account = accountRac[url] ?: return@sumOf 0.0
                p.hostRac.coerceIn(0.0, account) * weight(url)
            } / total
        }
    }

    private fun key(url: String) = url.trim().trimEnd('/').lowercase()

    /**
     * One report per facility, in the order they were added, then one for the machines in
     * none (if any). [summaries] holds the latest summary per server id.
     */
    fun reports(settings: AppSettings, summaries: Map<String, Summary>): List<FacilityReport> {
        val shares = racShares(summaries)
        val grcPerDay = walletGrcPerDay(summaries)
        val groups = settings.facilities.map { f -> f to settings.servers.filter { it.facilityId == f.id } } +
            listOf(null to settings.servers.filter { settings.facilityOf(it) == null })
        return groups.filter { (f, servers) -> f != null || servers.isNotEmpty() }.map { (f, servers) ->
            report(f, servers.map { it.id }, summaries, shares, grcPerDay, settings.grcPrice)
        }
    }

    internal fun report(
        facility: Facility?,
        serverIds: List<String>,
        summaries: Map<String, Summary>,
        shares: Map<String, Double>,
        accountGrcPerDay: Double?,
        grcPrice: Double?,
    ): FacilityReport {
        val power = serverIds.mapNotNull { summaries[it]?.power?.data }
        val watts = power.takeIf { it.isNotEmpty() }?.sumOf { it.billingWatts }
        val kwh = watts?.let(::kwhPerDay)
        val cost = if (facility != null && kwh != null) kwh * facility.ratePerKwh else null
        val share = serverIds.mapNotNull { shares[it] }.takeIf { it.isNotEmpty() }?.sum()
        val grc = if (share != null && accountGrcPerDay != null) share * accountGrcPerDay else null
        val value = if (grc != null && grcPrice != null) grc * grcPrice else null
        return FacilityReport(
            facility = facility,
            serverIds = serverIds,
            metered = power.size,
            watts = watts,
            wattsNow = power.takeIf { it.isNotEmpty() }?.sumOf { it.watts },
            kwhPerDay = kwh,
            costPerDay = cost,
            racShare = share,
            grcPerDay = grc,
            costPerGrc = if (cost != null && grc != null && grc > 0) cost / grc else null,
            valuePerDay = value,
            netPerDay = if (value != null && cost != null) value - cost else null,
        )
    }
}
