package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.eq.IosEqualizer
import com.metrolist.music.eq.data.ParametricEQParser
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

// The equalizer page: the profiles Android's equalizer screen lists, read from the same repository.

data class EqualizerProfile(val id: String, val name: String, val bandCount: Int)

data class EqualizerState(
    val profiles: List<EqualizerProfile>,
    /** Null while no profile is applied. */
    val activeId: String?,
)

private val scope =
    CoroutineScope(
        SupervisorJob() + Dispatchers.Main +
            CoroutineExceptionHandler { _, e -> Logger.e(e, "Equalizer") { "An equalizer action failed" } },
    )

private val repository get() = SharedDependencies.equalizerProfiles

/** As MusicService: the stored active profile is applied at launch and whenever it changes. */
internal fun startEqualizer() {
    val service = SharedDependencies.equalizerService
    service.addAudioProcessor(IosEqualizer)
    scope.launch {
        repository.activeProfile.collect { profile ->
            if (profile != null) service.applyProfile(profile) else service.disable()
        }
    }
}

fun equalizerState(): Flow<EqualizerState> =
    combine(repository.profiles, repository.activeProfile) { _, active ->
        EqualizerState(
            repository.getSortedProfiles().map { EqualizerProfile(it.id, it.deviceModel, it.bands.size) },
            active?.id,
        )
    }

/** Applies the profile and keeps it for the next launch; null turns the equalizer off. */
fun selectEqualizerProfile(id: String?) {
    scope.launch { repository.setActiveProfile(id) }
}

fun deleteEqualizerProfile(id: String) {
    scope.launch { repository.deleteProfile(id) }
}

/**
 * Stores the text of an AutoEq ParametricEQ file as a profile named after the file. Throws with a
 * message for the user when the text is not a usable profile.
 */
@Throws(Throwable::class)
suspend fun importEqualizerProfile(fileName: String, content: String) {
    val parsed = ParametricEQParser.parseText(content)
    // Android's wording, which is not localized there either.
    ParametricEQParser.validate(parsed).firstOrNull()?.let { throw IllegalArgumentException("Invalid EQ file: $it") }
    repository.importCustomProfile(fileName.removeSuffix(".txt"), parsed)
}
