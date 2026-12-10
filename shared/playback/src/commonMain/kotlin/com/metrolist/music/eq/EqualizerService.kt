package com.metrolist.music.eq

import co.touchlab.kermit.Logger
import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.SavedEQProfile

/**
 * Service for managing custom EQ using ExoPlayer's AudioProcessor
 * Supports 10+ band Parametric EQ format (APO)
 */
class EqualizerService() {

    private val audioProcessors = mutableListOf<EqualizerSink>()
    private var pendingProfile: SavedEQProfile? = null
    private var shouldDisable: Boolean = false

    companion object {
        private const val TAG = "EqualizerService"
    }

    /**
     * Add an audio processor instance
     * This should be called when ExoPlayer is initialized
     */
    fun addAudioProcessor(processor: EqualizerSink) {
        audioProcessors.add(processor)
        Logger.d(tag = TAG) { "Audio processor added. Total: ${audioProcessors.size}" }

        // Apply pending profile if one was set before processor was available
        val profile = pendingProfile
        if (shouldDisable) {
            processor.disable()
            // Don't clear shouldDisable here, as we might add more processors
        } else if (profile != null) {
            applyProfileToProcessor(processor, profile)
            // Don't clear pendingProfile here
        }
    }

    /**
     * Remove an audio processor instance
     */
    fun removeAudioProcessor(processor: EqualizerSink) {
        audioProcessors.remove(processor)
    }

    /**
     * Apply an EQ profile
     * If audio processor is not set, stores as pending profile
     */
    fun applyProfile(profile: SavedEQProfile): Result<Unit> {
        if (audioProcessors.isEmpty()) {
            Logger.w(tag = TAG) { "No audio processors set yet. Storing profile as pending: ${profile.name}" }
            pendingProfile = profile
            shouldDisable = false
            return Result.success(Unit)
        }

        pendingProfile = profile // Keep it for future processors
        shouldDisable = false
        
        var success = true
        var lastError: Exception? = null

        audioProcessors.forEach { processor ->
            try {
                applyProfileToProcessor(processor, profile)
            } catch (e: Exception) {
                success = false
                lastError = e
            }
        }

        return if (success) Result.success(Unit) else Result.failure(lastError ?: Exception("Unknown error"))
    }

    private fun applyProfileToProcessor(processor: EqualizerSink, profile: SavedEQProfile) {
        val parametricEQ = ParametricEQ(
            preamp = profile.preamp,
            bands = profile.bands
        )
        processor.applyProfile(parametricEQ)
    }

    /**
     * Disable the equalizer (flat response)
     * If audio processor is not set, stores pending disable request
     */
    fun disable() {
        if (audioProcessors.isEmpty()) {
            Logger.w(tag = TAG) { "No audio processors set yet. Storing disable as pending" }
            shouldDisable = true
            pendingProfile = null
            return
        }

        shouldDisable = true // Keep state
        pendingProfile = null

        audioProcessors.forEach { processor ->
            try {
                processor.disable()
            } catch (e: Exception) {
                Logger.e(tag = TAG) { "Failed to disable equalizer: ${e.message}" }
            }
        }
        Logger.d(tag = TAG) { "Equalizer disabled on all processors" }
    }

    /**
     * Check if audio processor is set
     */
    fun isInitialized(): Boolean {
        return audioProcessors.isNotEmpty()
    }

    /**
     * Check if equalizer is enabled
     */
    fun isEnabled(): Boolean {
        return audioProcessors.any { it.isEnabled() }
    }

    /**
     * Release resources (not needed for AudioProcessor, but kept for API compatibility)
     */
    fun release() {
        // AudioProcessor is managed by ExoPlayer, we just clear our reference
        audioProcessors.clear()
        Logger.d(tag = TAG) { "Audio processor references cleared" }
    }
}
