package asia.iceleo.study.ui

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.SharedPreferencesMigration
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private val Context.appearanceSettings by preferencesDataStore(
    name = "appearance",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
    produceMigrations = { context ->
        listOf(SharedPreferencesMigration(context, "settings", setOf("appearance")))
    },
)

@HiltViewModel
internal class AppearanceViewModel @Inject constructor(
    @ApplicationContext context: Context,
) : ViewModel() {
    private val settings = context.appearanceSettings
    private val key = stringPreferencesKey("appearance")
    val appearance = settings.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { StudyAppearance.fromPreference(it[key]) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, StudyAppearance.SYSTEM)

    fun select(choice: StudyAppearance) {
        viewModelScope.launch {
            try {
                settings.edit { it[key] = choice.name }
            } catch (_: IOException) {
                // The UI continues to reflect the last persisted preference.
            }
        }
    }
}
