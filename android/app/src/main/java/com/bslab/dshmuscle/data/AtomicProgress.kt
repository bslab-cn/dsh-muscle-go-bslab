package com.bslab.dshmuscle.data

/**
 * Pure-Kotlin gate and state machine for experimental local vivo/iQOO atomic progress extras.
 * Disabled by default: requires an approved scene code and positive template ID from app-private
 * manifest metadata. No real or fabricated scene codes are embedded in source code.
 */
data class AtomicProgressConfig(
    val scene: String,
    val template: Int,
)

data class AtomicTaskKey(
    val hostId: String,
    val connectionGen: Long,
    val sessionId: String,
) {
    val isValid: Boolean
        get() = hostId.isNotBlank() && connectionGen > 0L && sessionId.isNotBlank()
}

data class AtomicProgressPayload(
    val operation: Int,
    val title: String,
    val content: String,
)

data class AtomicTransition(
    val finishPrevious: AtomicProgressPayload? = null,
    val current: AtomicProgressPayload? = null,
    val previousKey: AtomicTaskKey? = null,
)

sealed interface AtomicStepDecision {
    data object IgnoredStale : AtomicStepDecision
    data object IgnoredDuplicate : AtomicStepDecision
    data object PlainOnly : AtomicStepDecision
    data class FinishOnly(
        val finishPrevious: AtomicProgressPayload,
        val previousKey: AtomicTaskKey?,
    ) : AtomicStepDecision

    data class Emit(
        val finishPrevious: AtomicProgressPayload?,
        val previousKey: AtomicTaskKey?,
        val current: AtomicProgressPayload,
    ) : AtomicStepDecision
}

object AtomicProgressPolicy {
    const val META_APPROVED_SCENE = "com.bslab.dshmuscle.vivo.APPROVED_SCENE"
    const val META_APPROVED_TEMPLATE = "com.bslab.dshmuscle.vivo.APPROVED_TEMPLATE"

    const val OP_CREATE = 0
    const val OP_UPDATE = 1
    const val OP_FINISH = 2

    private const val MAX_SCENE_LENGTH = 64
    private val SCENE_REGEX = Regex("^[A-Za-z0-9._:-]+$")

    /** Exact vendor/brand match only (no substring contains matching). */
    fun isTargetVendor(manufacturer: String?, brand: String?): Boolean {
        val m = manufacturer?.trim()?.lowercase().orEmpty()
        val b = brand?.trim()?.lowercase().orEmpty()
        return m == "vivo" || m == "iqoo" || b == "vivo" || b == "iqoo"
    }

    /** Returns validated config only on vivo/iQOO with both valid approved scene and positive template. */
    fun resolveConfig(
        manufacturer: String?,
        brand: String?,
        approvedScene: String?,
        approvedTemplate: Int?,
    ): AtomicProgressConfig? {
        if (!isTargetVendor(manufacturer, brand)) return null
        val scene = approvedScene?.trim().orEmpty()
        if (scene.isEmpty() || scene.length > MAX_SCENE_LENGTH || !SCENE_REGEX.matches(scene)) {
            return null
        }
        val template = approvedTemplate ?: return null
        if (template <= 0) return null
        return AtomicProgressConfig(scene = scene, template = template)
    }

    fun normalizeCounts(done: Int, total: Int): Pair<Int, Int> =
        if (QuickApprovalPolicy.isSafeProgressCountValid(done, total)) done to total else 0 to 0
}

/**
 * Tracks a single active atomic progress lifecycle bound to `(hostId, connectionGen, sessionId)`.
 * Drops all progress/finish callbacks strictly older than [lastGen] even after [onFinish],
 * suppresses duplicate updates, and finishes the previous active task on task switch or fallback
 * to a non-selected task.
 */
class AtomicProgressStateMachine {
    private val lock = Any()
    private var activeKey: AtomicTaskKey? = null
    private var lastGen: Long = 0L
    private var lastDone: Int = -1
    private var lastTotal: Int = -1

    fun isStaleGen(gen: Long): Boolean = synchronized(lock) { gen < lastGen }

    fun decide(
        key: AtomicTaskKey,
        done: Int,
        total: Int,
        isSelectedActiveTask: Boolean,
    ): AtomicStepDecision = synchronized(lock) {
        if (key.connectionGen < lastGen) {
            return@synchronized AtomicStepDecision.IgnoredStale
        }
        if (key.connectionGen > lastGen) {
            lastGen = key.connectionGen
        }
        val currentActive = activeKey
        if (!isSelectedActiveTask || !key.isValid) {
            if (currentActive != null) {
                activeKey = null
                lastDone = -1
                lastTotal = -1
                return@synchronized AtomicStepDecision.FinishOnly(
                    finishPrevious = finishPayload("上一任务已切换，解锁后打开应用查看详情"),
                    previousKey = currentActive,
                )
            }
            return@synchronized AtomicStepDecision.PlainOnly
        }

        val (normDone, normTotal) = AtomicProgressPolicy.normalizeCounts(done, total)
        val safeTitle = QuickApprovalPolicy.formatProgressTitle(normDone, normTotal)
        val safeBody = QuickApprovalPolicy.formatProgressBody(normDone, normTotal)

        if (currentActive == null) {
            activeKey = key
            lastDone = normDone
            lastTotal = normTotal
            return@synchronized AtomicStepDecision.Emit(
                finishPrevious = null,
                previousKey = null,
                current = AtomicProgressPayload(
                    operation = AtomicProgressPolicy.OP_CREATE,
                    title = safeTitle,
                    content = safeBody,
                ),
            )
        }
        if (currentActive == key) {
            if (normDone == lastDone && normTotal == lastTotal) {
                return@synchronized AtomicStepDecision.IgnoredDuplicate
            }
            lastDone = normDone
            lastTotal = normTotal
            return@synchronized AtomicStepDecision.Emit(
                finishPrevious = null,
                previousKey = null,
                current = AtomicProgressPayload(
                    operation = AtomicProgressPolicy.OP_UPDATE,
                    title = safeTitle,
                    content = safeBody,
                ),
            )
        }

        activeKey = key
        lastDone = normDone
        lastTotal = normTotal
        AtomicStepDecision.Emit(
            finishPrevious = finishPayload("上一任务已切换，解锁后打开应用查看详情"),
            previousKey = currentActive,
            current = AtomicProgressPayload(
                operation = AtomicProgressPolicy.OP_CREATE,
                title = safeTitle,
                content = safeBody,
            ),
        )
    }

    fun onProgress(
        key: AtomicTaskKey,
        done: Int,
        total: Int,
        isSelectedActiveTask: Boolean,
    ): AtomicTransition? = when (val step = decide(key, done, total, isSelectedActiveTask)) {
        is AtomicStepDecision.Emit -> AtomicTransition(
            finishPrevious = step.finishPrevious,
            current = step.current,
            previousKey = step.previousKey,
        )
        else -> null
    }

    fun onFinish(expectedGen: Long? = null): AtomicProgressPayload? = synchronized(lock) {
        if (expectedGen != null) {
            if (expectedGen < lastGen) {
                return@synchronized null
            }
            if (expectedGen > lastGen) {
                lastGen = expectedGen
            }
        }
        if (activeKey == null) return@synchronized null
        activeKey = null
        lastDone = -1
        lastTotal = -1
        finishPayload("解锁后打开应用查看详情")
    }

    /** Resets active state after a failed notify call while keeping [lastGen]. */
    fun resetActiveOnly() = synchronized(lock) {
        activeKey = null
        lastDone = -1
        lastTotal = -1
    }

    fun hasActive(): Boolean = synchronized(lock) { activeKey != null }

    fun activeKey(): AtomicTaskKey? = synchronized(lock) { activeKey }

    private fun finishPayload(content: String): AtomicProgressPayload =
        AtomicProgressPayload(
            operation = AtomicProgressPolicy.OP_FINISH,
            title = "任务已结束",
            content = content,
        )
}
