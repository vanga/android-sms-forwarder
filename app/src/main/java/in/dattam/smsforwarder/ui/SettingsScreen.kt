package `in`.dattam.smsforwarder.ui

import android.app.Application
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import `in`.dattam.smsforwarder.data.AppDefaults
import `in`.dattam.smsforwarder.data.SettingsRepo
import `in`.dattam.smsforwarder.notification.NotificationAccessHelper
import `in`.dattam.smsforwarder.sms.DefaultSmsApp
import `in`.dattam.smsforwarder.service.ForwardingService
import `in`.dattam.smsforwarder.sms.SimHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SettingsRepo(app)
    suspend fun load(): AppDefaults = repo.flow.first()
    fun save(d: AppDefaults, onDone: () -> Unit) = viewModelScope.launch {
        repo.save(d); onDone()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onDone: () -> Unit, vm: SettingsViewModel = viewModel()) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var loaded by remember { mutableStateOf(false) }
    var headers by remember { mutableStateOf(SAMPLE_HEADERS_JSON) }
    var bodyTemplate by remember { mutableStateOf(SAMPLE_BODY_TEMPLATE) }
    var mobile by remember { mutableStateOf("") }
    var mobileSim2 by remember { mutableStateOf("") }
    var isDefaultSms by remember { mutableStateOf(DefaultSmsApp.isDefault(ctx)) }
    var simHint by remember { mutableStateOf<String?>(null) }
    var enhancedReliability by remember { mutableStateOf(false) }
    var notificationAccessGranted by remember {
        mutableStateOf(NotificationAccessHelper.isEnabled(ctx))
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationAccessGranted = NotificationAccessHelper.isEnabled(ctx)
                isDefaultSms = DefaultSmsApp.isDefault(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val headersError = remember(headers) { validateJsonObject(headers) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        ForwardingService.start(ctx)
        requestBatteryExemption(ctx)
        onDone()
    }

    LaunchedEffect(Unit) {
        val d = vm.load()
        headers = prettyJson(d.headersJson)
        bodyTemplate = d.bodyTemplate.let { if (it.isBlank()) SAMPLE_BODY_TEMPLATE else prettyJson(it) }
        mobile = d.mobileNumber
        mobileSim2 = d.mobileNumberSim2
        enhancedReliability = d.enhancedReliability
        // Auto-populate mobile from SIM if user hasn't set one yet. Indian
        // carriers often leave this empty on the SIM — user just types it.
        if (mobile.isBlank()) {
            SimHelper.readMobileNumber(ctx)?.takeIf { it.isNotBlank() }?.let {
                mobile = it
                simHint = "Auto-filled from SIM — edit if wrong."
            }
        }
        loaded = true
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Defaults") }) }) { pad ->
        if (!loaded) {
            Box(
                modifier = Modifier.fillMaxSize().padding(pad),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(
            Modifier.padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "These apply to every rule that leaves the corresponding field blank. " +
                    "Good for auth tokens, a shared body template, and the device's phone number.",
            )

            OutlinedTextField(
                mobile,
                { mobile = it.filter(Char::isDigit).take(10) },
                label = { Text("SIM 1 mobile number *") },
                placeholder = { Text("10 digits, no country code") },
                supportingText = {
                    val isValid = mobile.length == 10
                    when {
                        !isValid -> Text(
                            "Required. Enter 10 digits.",
                            color = MaterialTheme.colorScheme.error,
                        )
                        simHint != null -> Text(simHint!!)
                        else -> Text("%mobile% uses this number for SMS received on SIM 1, or on any SIM when SIM 2 is blank.")
                    }
                },
                isError = mobile.isNotEmpty() && mobile.length != 10,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                mobileSim2,
                { mobileSim2 = it.filter(Char::isDigit).take(10) },
                label = { Text("SIM 2 mobile number (dual-SIM only)") },
                placeholder = { Text("Leave blank on a single-SIM phone") },
                supportingText = {
                    if (mobileSim2.isNotEmpty() && mobileSim2.length != 10) {
                        Text("Enter 10 digits, or leave blank.", color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(
                            "%mobile% uses this number for SMS received on SIM 2. When set, an SMS " +
                                "whose SIM cannot be detected is not sent with a guessed number.",
                        )
                    }
                },
                isError = mobileSim2.isNotEmpty() && mobileSim2.length != 10,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                headers, { headers = it },
                label = { Text("Default Headers JSON") },
                isError = headersError != null,
                supportingText = {
                    Text(
                        headersError ?: (
                            "Shared across all rules. Typical use: a shared-secret token " +
                                "header so your server can authenticate the webhook."
                            )
                    )
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp),
                minLines = 3,
            )
            TextButton(
                onClick = { headers = prettyJson(headers) },
                modifier = Modifier.align(Alignment.End),
            ) { Text("Format JSON") }

            OutlinedTextField(
                bodyTemplate, { bodyTemplate = it },
                label = { Text("Default Body Template") },
                supportingText = { Text("Used by every rule that leaves its own template blank.") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                minLines = 5,
            )
            TextButton(
                onClick = { bodyTemplate = prettyJson(bodyTemplate) },
                modifier = Modifier.align(Alignment.End),
            ) { Text("Format JSON") }
            PlaceholderHelper(onInsert = { bodyTemplate += it })

            Text("Delivery reliability", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Enhanced reliability")
                    Text(
                        "Optional. Keeps SMS Forwarder running and asks Android for unrestricted " +
                            "battery use. Enable this only if standard mode misses messages.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = enhancedReliability,
                    onCheckedChange = { enhancedReliability = it },
                )
            }

            Text("Notification suppression", style = MaterialTheme.typography.titleMedium)
            Text(
                if (notificationAccessGranted) {
                    "Notification Access is granted. Rules with 'Suppress SMS notification' enabled " +
                        "will dismiss the SMS app's notification and trigger Mark as read when available."
                } else {
                    "Notification Access is not granted. Enable it to allow rules with " +
                        "'Suppress SMS notification' to dismiss and mark SMS notifications as read."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (!notificationAccessGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Text(
                    "For sideloaded installs on Android 13+, if the toggle is greyed out, open " +
                        "App info → ⋮ → Allow restricted settings first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { NotificationAccessHelper.openSettings(ctx) }) {
                    Text(if (notificationAccessGranted) "Notification Access (Granted)" else "Grant Notification Access")
                }
                if (!notificationAccessGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    TextButton(onClick = { NotificationAccessHelper.openAppInfo(ctx) }) {
                        Text("App info")
                    }
                }
            }

            Text("Default SMS app", style = MaterialTheme.typography.titleMedium)
            Text(
                if (isDefaultSms) {
                    "SMS Forwarder is the default SMS app. It stores incoming SMS itself, so rules " +
                        "with 'Delete SMS after forwarding' can remove forwarded messages. It does " +
                        "not show new-message notifications, send SMS or handle MMS."
                } else {
                    "Optional, for dedicated forwarding phones. Rules can delete forwarded SMS only " +
                        "while SMS Forwarder is the default SMS app. The phone's messaging app then " +
                        "stops notifying about new SMS and cannot send, and MMS is not received."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = {
                    if (isDefaultSms) {
                        runCatching {
                            ctx.startActivity(
                                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    } else {
                        runCatching { ctx.startActivity(DefaultSmsApp.requestIntent(ctx)) }
                    }
                },
            ) { Text(if (isDefaultSms) "Change default SMS app" else "Make default SMS app") }

            Button(
                onClick = {
                    vm.save(
                        AppDefaults(
                            headersJson = headers.ifBlank { "{}" },
                            bodyTemplate = bodyTemplate,
                            mobileNumber = mobile,
                            mobileNumberSim2 = mobileSim2,
                            enhancedReliability = enhancedReliability,
                        ),
                    ) {
                        if (enhancedReliability) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                ForwardingService.start(ctx)
                                requestBatteryExemption(ctx)
                                onDone()
                            }
                        } else {
                            ctx.stopService(Intent(ctx, ForwardingService::class.java))
                            onDone()
                        }
                    }
                },
                enabled = mobile.length == 10 &&
                    (mobileSim2.isEmpty() || mobileSim2.length == 10) &&
                    headersError == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Save") }
        }
    }
}

private fun requestBatteryExemption(context: android.content.Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${context.packageName}"))
        )
    }
}
