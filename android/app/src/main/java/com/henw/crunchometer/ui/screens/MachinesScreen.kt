package com.henw.crunchometer.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.henw.crunchometer.data.AppSettings
import com.henw.crunchometer.data.Energy
import com.henw.crunchometer.data.FacilityReport
import com.henw.crunchometer.data.Server
import com.henw.crunchometer.data.Summary
import com.henw.crunchometer.ui.MachineState
import com.henw.crunchometer.ui.components.EmptyNote
import com.henw.crunchometer.ui.components.Pill
import com.henw.crunchometer.ui.components.SectionCard
import com.henw.crunchometer.ui.components.StatRow
import com.henw.crunchometer.ui.components.fmt
import com.henw.crunchometer.ui.components.formatMoney
import com.henw.crunchometer.ui.components.formatPrice
import com.henw.crunchometer.ui.components.formatNumber
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One card per machine, grouped under a cost card per facility once there are facilities.
 * Shown with two or more machines, or any facility.
 */
@Composable
fun MachinesScreen(
    settings: AppSettings,
    reports: List<FacilityReport>,
    machine: (String) -> MachineState,
    nameOf: (Server) -> String,
    selectedId: String?,
    onOpen: (String) -> Unit,
    contentPadding: PaddingValues,
) {
    val byId = settings.servers.associateBy { it.id }
    LazyColumn(contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        fun LazyListScope.machines(ids: List<String>) {
            items(ids.mapNotNull { byId[it] }, key = { it.id }) { server ->
                MachineCard(nameOf(server), machine(server.id), server.id == selectedId) { onOpen(server.id) }
            }
        }
        if (settings.facilities.isEmpty()) {
            machines(settings.servers.map { it.id })
            item {
                EmptyNote("To see what your machines cost to run against what they earn, " +
                    "group them into facilities in Settings.")
            }
            return@LazyColumn
        }
        reports.forEach { r ->
            val f = r.facility
            if (f != null) {
                item(key = "facility-${f.id}") { FacilityCard(r, settings.currency, settings.grcPrice) }
            } else {
                item(key = "no-facility") {
                    Text(
                        "Not in a facility",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
            machines(r.serverIds)
        }
    }
}

@Composable
private fun FacilityCard(r: FacilityReport, currency: String, grcPrice: Double?) {
    val c = MaterialTheme.colorScheme
    val f = r.facility ?: return
    SectionCard(
        title = f.name.ifBlank { "Facility" },
        trailing = {
            Pill("${formatPrice(f.ratePerKwh, currency)}/kWh", c.secondaryContainer, c.onSecondaryContainer)
        },
    ) {
        if (r.serverIds.isEmpty()) {
            EmptyNote("No machines here yet. Add some under Settings → Facilities.")
            return@SectionCard
        }
        // One per line: side by side, they wrap on a narrow phone.
        BigStat(formatMoney(r.costPerDay, currency), "electricity a day")
        BigStat(grc(r.grcPerDay), "earned a day")
        r.netPerDay?.let { net ->
            val profit = net >= 0
            Text(
                (if (profit) "Profit " else "Loss ") + formatMoney(abs(net), currency) + " a day, " +
                    formatMoney(abs(net) * Energy.DAYS_PER_MONTH, currency) + " a month",
                style = MaterialTheme.typography.titleMedium,
                color = if (profit) c.primary else c.error,
            )
        }
        HorizontalDivider()
        StatRow("Power", powerText(r))
        StatRow("Energy", r.kwhPerDay?.let {
            "${formatNumber(it, 1)} kWh/day · ${formatNumber(it * Energy.DAYS_PER_MONTH, 0)} kWh/month"
        } ?: "—")
        StatRow("Electricity per month", formatMoney(r.costPerDay?.times(Energy.DAYS_PER_MONTH), currency))
        StatRow("Cost per GRC earned", formatPrice(r.costPerGrc, currency))
        if (grcPrice != null) {
            StatRow("GRC price", formatPrice(grcPrice, currency))
            StatRow("Earnings value per day", formatMoney(r.valuePerDay, currency))
        }
        r.racShare?.let { StatRow("Share of your research", "${(it * 100).roundToInt()}%") }

        val missing = r.serverIds.size - r.metered
        if (missing > 0) {
            EmptyNote(
                if (r.metered == 0) "These machines don't report power yet. Update crunch-o-meter on them."
                else "$missing of ${r.serverIds.size} machines don't report power yet, so the cost is low. " +
                    "Update crunch-o-meter on them."
            )
        }
        when {
            r.grcPerDay == null && r.racShare == null -> EmptyNote("Earnings need BOINC data from these machines.")
            r.grcPerDay == null -> EmptyNote(
                "Earnings need a Gridcoin wallet earning rate: run the wallet on one of your machines " +
                    "and give it a few minutes."
            )
            else -> EmptyNote(
                "Earnings are your wallet's GRC per day, split by each machine's share of your BOINC RAC."
            )
        }
    }
}

@Composable
private fun BigStat(value: String, caption: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        Text(
            caption,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    }
}

private fun powerText(r: FacilityReport): String {
    val now = r.wattsNow ?: return "—"
    val avg = r.watts
    return if (avg != null && abs(avg - now) >= 1) "${fmt(now, " W")} now · ${fmt(avg, " W")} average"
    else fmt(now, " W")
}

private fun grc(value: Double?): String = if (value == null) "—" else formatNumber(value, 2) + " GRC"

@Composable
private fun MachineCard(name: String, m: MachineState, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = if (selected) c.surfaceContainerHigh else c.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                when {
                    m.error != null -> Pill("offline", c.errorContainer, c.onErrorContainer)
                    m.summary != null -> Pill("online", c.primaryContainer, c.onPrimaryContainer)
                    else -> Pill("connecting", c.surfaceContainerHighest, c.onSurfaceVariant)
                }
            }
            val s = m.summary
            if (s != null) MachineStats(s)
            m.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = c.error)
            }
        }
    }
}

@Composable
private fun MachineStats(s: Summary) {
    s.boinc.data?.counts?.let {
        val queued = it.waiting + it.transferring + it.suspended
        StatRow("Tasks", "${it.running} running · $queued queued")
    }
    s.system.data?.let { sys ->
        StatRow("CPU", fmt(sys.cpu.usagePercent, "%") + (sys.cpu.tempC?.let { " · ${fmt(it, " °C")}" } ?: ""))
        if (sys.gpus.isNotEmpty()) {
            // Several GPUs: average load, hottest card.
            val util = sys.gpus.mapNotNull { it.utilPercent }.takeIf { it.isNotEmpty() }?.average()
            val temp = sys.gpus.mapNotNull { it.tempC }.maxOrNull()
            val label = if (sys.gpus.size > 1) "GPUs (${sys.gpus.size})" else "GPU"
            StatRow(label, fmt(util, "%") + (temp?.let { " · ${fmt(it, " °C")}" } ?: ""))
        }
    }
    s.power.data?.let { StatRow("Power", fmt(it.watts, " W")) }
    // Host RAC, not magnitude: magnitude is per CPID, so it would double-count across machines.
    s.boinc.data?.projects?.let { projects ->
        StatRow("Host RAC", formatNumber(projects.sumOf { it.hostRac }))
    }
}
