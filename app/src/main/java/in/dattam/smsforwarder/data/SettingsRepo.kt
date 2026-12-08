package `in`.dattam.smsforwarder.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** App-wide defaults applied when a rule leaves the corresponding field blank. */
data class AppDefaults(
    val headersJson: String,
    val bodyTemplate: String,
    /** SIM 1's number, or the only number on a single-SIM phone. */
    val mobileNumber: String,
    /** SIM 2's number on a dual-SIM phone; blank means %mobile% always uses [mobileNumber]. */
    val mobileNumberSim2: String = "",
    val enhancedReliability: Boolean,
) {
    /**
     * The number %mobile% stands for on an SMS received on [sim] (1 or 2; 0 = undetected).
     * Null when two numbers are configured and the slot is unknown: guessing would label
     * the OTP with the other SIM's number.
     */
    fun mobileFor(sim: Int): String? = when {
        mobileNumberSim2.isBlank() -> mobileNumber
        sim == 1 -> mobileNumber
        sim == 2 -> mobileNumberSim2
        else -> null
    }

    companion object {
        const val DEFAULT_HEADERS_JSON = "{\n  \"X-Api-Key\": \"replace-with-your-shared-secret\"\n}"
    }
}

private val Context.dataStore by preferencesDataStore(name = "app_defaults")

class SettingsRepo(private val ctx: Context) {
    private object Keys {
        val HEADERS = stringPreferencesKey("default_headers_json")
        val BODY = stringPreferencesKey("default_body_template")
        val MOBILE = stringPreferencesKey("default_mobile_number")
        val MOBILE_SIM2 = stringPreferencesKey("default_mobile_number_sim2")
        val ENHANCED_RELIABILITY = booleanPreferencesKey("enhanced_reliability")
    }

    val flow: Flow<AppDefaults> = ctx.dataStore.data.map { p -> p.toDefaults() }

    suspend fun current(): AppDefaults = flow.first()

    suspend fun save(d: AppDefaults) {
        ctx.dataStore.edit { p ->
            p[Keys.HEADERS] = d.headersJson
            p[Keys.BODY] = d.bodyTemplate
            p[Keys.MOBILE] = d.mobileNumber
            p[Keys.MOBILE_SIM2] = d.mobileNumberSim2
            p[Keys.ENHANCED_RELIABILITY] = d.enhancedReliability
        }
    }

    private fun Preferences.toDefaults() = AppDefaults(
        headersJson = this[Keys.HEADERS] ?: AppDefaults.DEFAULT_HEADERS_JSON,
        bodyTemplate = this[Keys.BODY] ?: "",
        mobileNumber = this[Keys.MOBILE] ?: "",
        mobileNumberSim2 = this[Keys.MOBILE_SIM2] ?: "",
        enhancedReliability = this[Keys.ENHANCED_RELIABILITY] ?: false,
    )
}
