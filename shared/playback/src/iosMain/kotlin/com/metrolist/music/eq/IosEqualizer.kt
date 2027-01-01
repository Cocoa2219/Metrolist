package com.metrolist.music.eq

import com.metrolist.music.eq.data.FilterType
import com.metrolist.music.eq.data.ParametricEQ
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMutableAudioMix
import platform.AVFoundation.AVMutableAudioMixInputParameters
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.asset
import platform.AVFoundation.audioMix
import platform.AVFoundation.loadTracksWithMediaType
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFAllocatorDefault
import platform.MediaToolbox.MTAudioProcessingTapCallbacks
import platform.MediaToolbox.MTAudioProcessingTapCreate
import platform.MediaToolbox.MTAudioProcessingTapRefVar
import platform.MediaToolbox.kMTAudioProcessingTapCreationFlag_PostEffects
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * The iOS audio stage of [EqualizerService]. The filtering runs in the app, in the callbacks of an
 * audio processing tap; this holds the profile for them and puts the tap on player items. The same
 * tap also feeds the Now Playing background's beat analysis. While neither is wanted no item gets a
 * tap, so playback is exactly what it is without an equalizer.
 */
object IosEqualizer : EqualizerSink {
    private val mutableProfile = MutableStateFlow<List<Double>?>(null)

    /**
     * What the tap applies: the preamp in dB, then for each band its kind (0 peaking, 1 low shelf,
     * 2 high shelf), frequency in Hz, gain in dB and Q. Null means no equalization.
     */
    val profile: StateFlow<List<Double>?> = mutableProfile.asStateFlow()

    /**
     * The address of the app's MTAudioProcessingTapCallbacks, which must stay valid for good; 0 until
     * the app has set it, and until then nothing is processed.
     */
    var tapCallbacks: Long = 0

    /** Whether items get the tap without a profile too, for the Now Playing background's beat analysis. */
    val analysis = MutableStateFlow(false)

    private val mutableSing = MutableStateFlow(0)

    /** Singing along: 0 is off, anything else has the app's tap take the vocals off. A change needs a new tap. */
    val sing: StateFlow<Int> = mutableSing.asStateFlow()

    fun setSing(mode: Int) {
        mutableSing.value = mode
    }

    override fun applyProfile(parametricEQ: ParametricEQ) {
        mutableProfile.value =
            buildList {
                add(parametricEQ.preamp)
                parametricEQ.bands.filter { it.enabled }.take(ParametricEQ.MAX_BANDS).forEach { band ->
                    add(
                        when (band.filterType) {
                            FilterType.LSC -> 1.0
                            FilterType.HSC -> 2.0
                            // As Android's BiquadFilter: every other kind is filtered as a peak.
                            else -> 0.0
                        },
                    )
                    add(band.frequency)
                    add(band.gain)
                    add(band.q)
                }
            }
    }

    override fun disable() {
        mutableProfile.value = null
    }

    override fun isEnabled(): Boolean = profile.value != null

    /**
     * Routes [item]'s audio through the tap when a profile is applied or the beat analysis is wanted.
     * An item that already has one keeps it: its tap follows the profile by itself and passes the
     * audio on untouched once there is none. With [renew] it gets a new one, as [sing] asks for.
     */
    @OptIn(ExperimentalForeignApi::class)
    fun process(item: AVPlayerItem, renew: Boolean = false) {
        val callbacks = tapCallbacks.toCPointer<MTAudioProcessingTapCallbacks>() ?: return
        if (renew) item.audioMix = null
        if (!(isEnabled() || analysis.value || sing.value != 0) || item.audioMix != null) return
        // A stream's tracks are only known once its header has arrived.
        item.asset.loadTracksWithMediaType(AVMediaTypeAudio) { tracks, _ ->
            val track = tracks?.firstOrNull() as? AVAssetTrack ?: return@loadTracksWithMediaType
            dispatch_async(dispatch_get_main_queue()) {
                if (item.audioMix != null) return@dispatch_async
                memScoped {
                    val tap = alloc<MTAudioProcessingTapRefVar>()
                    val status = MTAudioProcessingTapCreate(kCFAllocatorDefault, callbacks, kMTAudioProcessingTapCreationFlag_PostEffects, tap.ptr)
                    if (status != 0) return@dispatch_async
                    val parameters = AVMutableAudioMixInputParameters.audioMixInputParametersWithTrack(track)
                    parameters.setAudioTapProcessor(tap.value)
                    // The parameters hold the tap from here on.
                    CFRelease(tap.value)
                    item.audioMix = AVMutableAudioMix().apply { setInputParameters(listOf(parameters)) }
                }
            }
        }
    }
}
