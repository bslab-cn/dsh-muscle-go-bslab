package com.bslab.dshmuscle.data

import kotlin.coroutines.cancellation.CancellationException

/**
 * Detected optional plugin capabilities for the currently connected desktop host.
 *
 * Defaults stay conservative (`true`) before probing completes so core entry points
 * remain visible until the host explicitly reports what is installed.
 */
data class HostCapabilities(
    val probed: Boolean = false,
    val hasFreefallScreen: Boolean = true,
    val hasHostOps: Boolean = true,
    val hasOmniPool: Boolean = true,
    val hasAgyPool: Boolean = true,
    val hasSpeechTranscribe: Boolean = true,
    val hasOfficePreview: Boolean = true,
) {
    /** Labels of optional plugins that were probed as absent on the current host. */
    val missingPlugins: List<String>
        get() = if (!probed) emptyList() else buildList {
            if (!hasFreefallScreen) add("freefall 副屏插件")
            if (!hasHostOps) add("/dsh-host 电脑息屏与维护插件")
            if (!hasOmniPool) add("/omni 多脑号池")
            if (!hasAgyPool) add("/agy 反重力号池")
            if (!hasSpeechTranscribe) add("语音转写插件")
            if (!hasOfficePreview) add("Office 文档预览")
        }
}

/**
 * Safely probes which optional extensions are installed on the connected computer.
 * Never throws uncaught exceptions (coroutine cancellation is still respected).
 */
object HostCapabilityProber {

    private val freefallCommands = setOf("freefall-screen", "freefall")
    private val hostOpsCommands = setOf("dsh-host", "screen-off", "screen-on")
    private val omniCommands = setOf("omni", "omni-pool", "omni_pool")
    private val agyCommands = setOf("agy", "agy-pool", "agy_pool")
    private val speechCommands = setOf("speech", "transcribe", "asr", "stt", "voice")
    private val officeCommands = setOf("office", "doc", "docx", "xlsx", "pdf", "preview")

    suspend fun probe(
        commands: List<SlashCommand>,
        freefallStatusProbe: (suspend () -> Boolean)? = null,
    ): HostCapabilities {
        val names = try {
            commands.map { it.name.trim().removePrefix("/").lowercase() }.toSet()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptySet()
        }

        val hasCommands = names.isNotEmpty()

        val hasFreefall = if (freefallStatusProbe != null) {
            try {
                freefallStatusProbe()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        } else if (hasCommands) {
            names.any { it in freefallCommands }
        } else {
            true
        }

        val hasHostOps = if (hasCommands) names.any { it in hostOpsCommands } else true
        val hasOmni = if (hasCommands) names.any { it in omniCommands } else true
        val hasAgy = if (hasCommands) names.any { it in agyCommands } else true
        val hasSpeech = if (hasCommands) names.any { it in speechCommands } else true
        val hasOffice = if (hasCommands) names.any { it in officeCommands } else true

        return HostCapabilities(
            probed = hasCommands || freefallStatusProbe != null,
            hasFreefallScreen = hasFreefall,
            hasHostOps = hasHostOps,
            hasOmniPool = hasOmni,
            hasAgyPool = hasAgy,
            hasSpeechTranscribe = hasSpeech,
            hasOfficePreview = hasOffice,
        )
    }
}
