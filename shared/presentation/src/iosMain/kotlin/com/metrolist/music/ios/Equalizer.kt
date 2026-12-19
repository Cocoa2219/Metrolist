package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.eq.IosEqualizer
import com.metrolist.music.eq.data.GitHubAutoEqSearch
import com.metrolist.music.eq.data.ParametricEQParser
import com.metrolist.music.eq.data.SavedEQProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The equalizer page: the profiles Android's equalizer screen lists, read from the same repository.

/** [source] is who measured an AutoEQ profile; null for a file imported by hand. */
data class EqualizerProfile(val id: String, val name: String, val bandCount: Int, val source: String?)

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
            repository.getSortedProfiles().map { EqualizerProfile(it.id, it.deviceModel, it.bands.size, it.source.takeUnless { source -> source == "unknown" }) },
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

// The headphone search of Android's AutoEQ wizard, on the same shared GitHub index.

/** A headphone model of the AutoEQ database and how many measurements it has. */
data class AutoEqModel(val name: String, val variantCount: Int)

/** One measurement of a model; its place in [autoEqVariants] is what [saveAutoEqProfiles] takes. */
data class AutoEqVariant(val label: String, val source: String, val rig: String)

private val autoEq by lazy { GitHubAutoEqSearch(PlatformContext.INSTANCE) }

/** True once the database has been downloaded; the search then loads it without asking, as on Android. */
fun isAutoEqDownloaded(): Boolean = autoEq.isDatabaseCached()

/** Downloads the database, or reads the copy of the last day; false when neither works. */
@Throws(CancellationException::class)
suspend fun loadAutoEq(): Boolean = autoEq.buildIndex()

/** The best matches first; an empty query lists every model. */
@Throws(CancellationException::class)
suspend fun searchAutoEq(query: String): List<AutoEqModel> =
    withContext(Dispatchers.Default) {
        autoEq.searchModels(query).map { (name, entries) -> AutoEqModel(name, entries.size) }
    }

@Throws(CancellationException::class)
suspend fun autoEqVariants(model: String): List<AutoEqVariant> =
    autoEqVariantEntries(model).map { AutoEqVariant(it.label, it.source, it.rig) }

/**
 * Downloads the measurements at [indices] of [autoEqVariants] and keeps them as profiles, with the
 * ids Android's wizard gives them. Returns how many could be saved.
 */
@Throws(Throwable::class)
suspend fun saveAutoEqProfiles(model: String, indices: List<Int>): Int {
    val modelId = model.lowercase().replace(" ", "_").replace(Regex("[^a-z0-9_]"), "")
    val entries = autoEqVariantEntries(model)
    val profiles =
        indices.mapNotNull { index ->
            val entry = entries.getOrNull(index) ?: return@mapNotNull null
            val eq = autoEq.loadEQ(entry) ?: return@mapNotNull null
            SavedEQProfile(
                id = "${modelId}_$index",
                name = entry.label,
                deviceModel = entry.label,
                source = entry.source,
                rig = entry.rig,
                bands = eq.bands,
                preamp = eq.preamp,
                isCustom = true,
            )
        }
    if (profiles.isNotEmpty()) repository.saveProfiles(profiles)
    return profiles.size
}

private suspend fun autoEqVariantEntries(model: String) = withContext(Dispatchers.Default) { autoEq.getVariantsForModel(model) }
