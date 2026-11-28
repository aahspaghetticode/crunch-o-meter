package com.henw.crunchometer.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.henw.crunchometer.alerts.Notifier
import com.henw.crunchometer.data.AlertSettings
import com.henw.crunchometer.data.AppSettings
import com.henw.crunchometer.data.DonationState
import com.henw.crunchometer.data.Donations
import com.henw.crunchometer.data.Facility
import com.henw.crunchometer.data.Server
import com.henw.crunchometer.ui.components.SectionCard
import com.henw.crunchometer.ui.components.formatPrice
import com.henw.crunchometer.ui.components.plainNumber
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    nameOf: (Server) -> String,
    onSaveServer: (Server) -> Unit,
    onDeleteServer: (String) -> Unit,
    onRefreshChange: (Int) -> Unit,
    onAlertsChange: (AlertSettings) -> Unit,
    onSaveFacility: (Facility, Set<String>) -> Unit,
    onDeleteFacility: (String) -> Unit,
    onCurrencyChange: (String) -> Unit,
    onGrcPriceChange: (Double?) -> Unit,
    onTest: suspend (Server) -> String,
    donations: DonationState,
    onShowDonation: () -> Unit,
    onDevCode: (String) -> Boolean,
    contentPadding: PaddingValues,
) {
    // The machine being added or edited. With none set up yet, start straight on a new one.
    var editingId by rememberSaveable { mutableStateOf(if (settings.servers.isEmpty()) Server.newId() else null) }
    var refresh by rememberSaveable(settings.refreshSeconds) { mutableStateOf(settings.refreshSeconds.toFloat()) }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val id = editingId
        if (id != null) {
            val existing = settings.servers.firstOrNull { it.id == id }
            ServerEditor(
                initial = existing ?: Server(id = id),
                isNew = existing == null,
                // The very first machine can't be cancelled: there'd be nothing to show.
                canCancel = settings.servers.isNotEmpty(),
                onTest = onTest,
                onSave = { onSaveServer(it); editingId = null },
                onDelete = { onDeleteServer(id); editingId = null },
                onCancel = { editingId = null },
            )
        } else {
            SectionCard(title = "Machines") {
                settings.servers.forEach { server ->
                    Row(
                        Modifier.fillMaxWidth().clickable { editingId = server.id }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(nameOf(server), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                server.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text("Edit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
                FilledTonalButton(onClick = { editingId = Server.newId() }) { Text("Add machine") }
            }
        }

        FacilitiesCard(settings, nameOf, onSaveFacility, onDeleteFacility, onCurrencyChange, onGrcPriceChange)

        SectionCard(title = "Refresh every ${refresh.roundToInt()} s") {
            Slider(
                value = refresh,
                onValueChange = { refresh = it },
                onValueChangeFinished = { onRefreshChange(refresh.roundToInt()) },
                valueRange = 2f..60f,
            )
            Text(
                "Only refreshes while the app is open.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        AlertsCard(settings.alerts, onAlertsChange)

        SupportCard(donations, onShowDonation, onDevCode)
    }
}

@Composable
private fun AlertsCard(alerts: AlertSettings, onChange: (AlertSettings) -> Unit) {
    val context = LocalContext.current
    // Re-read on resume: the user may have just allowed notifications in Android's settings.
    var allowed by remember { mutableStateOf(Notifier.canNotify(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = Notifier.canNotify(context)
        onPauseOrDispose { }
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = Notifier.canNotify(context)
    }
    var maxTemp by rememberSaveable(alerts.maxTempC) { mutableFloatStateOf(alerts.maxTempC.toFloat()) }

    fun set(new: AlertSettings) {
        // Android 13+ needs permission; ask when the first alert goes on.
        if (new.anyOn && !alerts.anyOn && !allowed && Build.VERSION.SDK_INT >= 33) {
            askPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        onChange(new)
    }

    SectionCard(title = "Notifications") {
        SwitchRow("Machine goes offline", "And when it's back", alerts.offline) { set(alerts.copy(offline = it)) }
        SwitchRow("Out of work", "No tasks running", alerts.outOfWork) { set(alerts.copy(outOfWork = it)) }
        SwitchRow("Task errors", "A task finished with an error", alerts.taskErrors) { set(alerts.copy(taskErrors = it)) }
        SwitchRow("Too hot", "CPU or GPU at ${maxTemp.roundToInt()} °C or more", alerts.tooHot) {
            set(alerts.copy(tooHot = it))
        }
        if (alerts.tooHot) {
            Slider(
                value = maxTemp,
                onValueChange = { maxTemp = it },
                onValueChangeFinished = { onChange(alerts.copy(maxTempC = maxTemp.roundToInt())) },
                valueRange = 60f..100f,
            )
        }
        Text(
            "Checked about every 15 minutes, also while the app is closed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (alerts.anyOn && !allowed) {
            Text(
                "Notifications are turned off for Crunch-o-meter, so these won't show.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            FilledTonalButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }) { Text("Open notification settings") }
        }
    }
}

/** "0,15" and "0.15" both mean 0.15; null for anything that isn't a number of zero or more. */
internal fun parseAmount(text: String): Double? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 && it.isFinite() }

@Composable
private fun FacilitiesCard(
    settings: AppSettings,
    nameOf: (Server) -> String,
    onSave: (Facility, Set<String>) -> Unit,
    onDelete: (String) -> Unit,
    onCurrencyChange: (String) -> Unit,
    onGrcPriceChange: (Double?) -> Unit,
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val id = editingId
    if (id != null) {
        val existing = settings.facilities.firstOrNull { it.id == id }
        FacilityEditor(
            initial = existing ?: Facility(id = id),
            isNew = existing == null,
            settings = settings,
            nameOf = nameOf,
            onSave = { f, servers -> onSave(f, servers); editingId = null },
            onDelete = { onDelete(id); editingId = null },
            onCancel = { editingId = null },
        )
        return
    }
    var currency by rememberSaveable(settings.currency) { mutableStateOf(settings.currency) }
    var price by rememberSaveable { mutableStateOf(settings.grcPrice?.let(::plainNumber) ?: "") }

    SectionCard(title = "Facilities") {
        Text(
            "Group machines by where they're plugged in, to see what their electricity costs " +
                "against the Gridcoin they earn.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        settings.facilities.forEach { f ->
            val count = settings.servers.count { it.facilityId == f.id }
            Row(
                Modifier.fillMaxWidth().clickable { editingId = f.id }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(f.name.ifBlank { "Facility" }, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "${formatPrice(f.ratePerKwh, settings.currency)} per kWh · " +
                            "$count ${if (count == 1) "machine" else "machines"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text("Edit", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        FilledTonalButton(onClick = { editingId = Server.newId() }) { Text("Add facility") }
        if (settings.facilities.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = currency,
                    onValueChange = {
                        currency = it.take(4)
                        if (currency.isNotBlank()) onCurrencyChange(currency.trim())
                    },
                    label = { Text("Currency") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = price,
                    onValueChange = {
                        price = it
                        if (it.isBlank()) onGrcPriceChange(null) else parseAmount(it)?.let(onGrcPriceChange)
                    },
                    label = { Text("GRC price") },
                    placeholder = { Text("optional") },
                    isError = price.isNotBlank() && parseAmount(price) == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(2f),
                )
            }
            Text(
                "With a GRC price, each facility shows its profit or loss. Without one, it shows " +
                    "what each GRC costs you in electricity.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FacilityEditor(
    initial: Facility,
    isNew: Boolean,
    settings: AppSettings,
    nameOf: (Server) -> String,
    onSave: (Facility, Set<String>) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name) }
    var rate by rememberSaveable(initial.id) {
        mutableStateOf(if (isNew) "" else plainNumber(initial.ratePerKwh))
    }
    var members by rememberSaveable(initial.id) {
        mutableStateOf(settings.servers.filter { it.facilityId == initial.id }.map { it.id })
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val parsedRate = parseAmount(rate)

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${initial.name.ifBlank { "this facility" }}?") },
            text = { Text("Its machines stay, in no facility.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    SectionCard(title = if (isNew) "Add facility" else "Edit facility") {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Name") },
            placeholder = { Text("Home, Garage, Office…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = rate,
            onValueChange = { rate = it },
            label = { Text("Electricity price per kWh (${settings.currency})") },
            supportingText = { Text("From your bill. Include delivery and taxes for the real cost.") },
            isError = rate.isNotBlank() && parsedRate == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Machines here", style = MaterialTheme.typography.titleSmall)
        if (settings.servers.isEmpty()) {
            Text("Add a machine first.", style = MaterialTheme.typography.bodySmall)
        }
        settings.servers.forEach { server ->
            val checked = server.id in members
            val elsewhere = settings.facilityOf(server)?.takeIf { it.id != initial.id }
            Row(
                Modifier.fillMaxWidth().clickable {
                    members = if (checked) members - server.id else members + server.id
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(nameOf(server), style = MaterialTheme.typography.bodyLarge)
                    if (elsewhere != null) {
                        Text(
                            if (checked) "Moves here from ${elsewhere.name}" else "In ${elsewhere.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = name.isNotBlank() && parsedRate != null,
                onClick = {
                    onSave(initial.copy(name = name.trim(), ratePerKwh = parsedRate ?: 0.0), members.toSet())
                },
            ) { Text("Save") }
            TextButton(onClick = onCancel) { Text("Cancel") }
            if (!isNew) {
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ServerEditor(
    initial: Server,
    isNew: Boolean,
    canCancel: Boolean,
    onTest: suspend (Server) -> String,
    onSave: (Server) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    var name by rememberSaveable(initial.id) { mutableStateOf(initial.name) }
    var url by rememberSaveable(initial.id) { mutableStateOf(initial.url) }
    var token by rememberSaveable(initial.id) { mutableStateOf(initial.token) }
    var showToken by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val candidate = initial.copy(name = name.trim(), url = url.trim(), token = token.trim())

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${initial.displayName()}?") },
            text = { Text("Its address and token are removed from this phone.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    SectionCard(title = if (isNew) "Add machine" else "Edit machine") {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Name (optional)") },
            supportingText = { Text("Leave empty to use the machine's hostname") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Server URL") },
            placeholder = { Text("https://myhost.tail1234.ts.net") },
            supportingText = { Text("Your tailscale serve address, or http://<host>.<tailnet>.ts.net:8765") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            label = { Text("API token") },
            singleLine = true,
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                TextButton(onClick = { showToken = !showToken }) { Text(if (showToken) "Hide" else "Show") }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(
                enabled = candidate.isConfigured && !testing,
                onClick = {
                    testing = true
                    testResult = null
                    scope.launch {
                        testResult = onTest(candidate)
                        testing = false
                    }
                },
            ) { Text(if (testing) "Testing…" else "Test connection") }
            Button(enabled = candidate.isConfigured, onClick = { onSave(candidate) }) { Text("Save") }
        }
        testResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (canCancel) TextButton(onClick = onCancel) { Text("Cancel") }
            if (!isNew) {
                TextButton(onClick = { confirmDelete = true }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun SupportCard(
    donations: DonationState,
    onShowDonation: () -> Unit,
    onDevCode: (String) -> Boolean,
) {
    var code by rememberSaveable { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }

    SectionCard(title = "Support") {
        val hasAddresses = Donations.ADDRESSES.isNotEmpty()
        Text(
            when {
                donations.silenced -> "Donation reminders are off. Thanks for using Crunch-o-meter."
                hasAddresses -> "Crunch-o-meter asks for a donation every few days. A dev code turns that off: " +
                    "find it in the source, or donate and email the transaction hash to ${Donations.CODE_EMAIL}."
                else -> "Donation addresses aren't set up yet."
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (hasAddresses) {
            FilledTonalButton(onClick = onShowDonation) { Text("Donation addresses") }
        }
        if (!donations.silenced && hasAddresses) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it; wrong = false },
                label = { Text("Dev code") },
                singleLine = true,
                isError = wrong,
                supportingText = if (wrong) ({ Text("That's not it.") }) else null,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                trailingIcon = {
                    TextButton(enabled = code.isNotBlank(), onClick = { wrong = !onDevCode(code) }) { Text("Apply") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
