package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AtomicProgressTest {

    @Test
    fun configDisabledByDefaultAndRejectsNonTargetVendorOrInvalidMetadata() {
        // Default missing metadata -> disabled.
        assertNull(AtomicProgressPolicy.resolveConfig("vivo", "vivo", null, null))
        assertNull(AtomicProgressPolicy.resolveConfig("iQOO", "vivo", "", 1))
        assertNull(AtomicProgressPolicy.resolveConfig("vivo", "vivo", "scene_ok", 0))
        assertNull(AtomicProgressPolicy.resolveConfig("vivo", "vivo", "scene_ok", -5))
        assertNull(AtomicProgressPolicy.resolveConfig("vivo", "vivo", "bad scene with space", 1))

        // Non-vivo/iQOO devices (including substring lookalikes) -> disabled even with valid metadata.
        assertNull(AtomicProgressPolicy.resolveConfig("Google", "google", "approved_demo", 1))
        assertNull(AtomicProgressPolicy.resolveConfig("Xiaomi", "Redmi", "approved_demo", 1))
        assertNull(AtomicProgressPolicy.resolveConfig("vivo-clone", "other", "approved_demo", 1))
        assertNull(AtomicProgressPolicy.resolveConfig("other", "myiqoo", "approved_demo", 1))

        // Target devices with both valid approved fields -> enabled.
        val vivoCfg = AtomicProgressPolicy.resolveConfig("vivo", "vivo", "approved_demo", 3)
        assertNotNull(vivoCfg)
        assertEquals("approved_demo", vivoCfg!!.scene)
        assertEquals(3, vivoCfg.template)

        val iqooCfg = AtomicProgressPolicy.resolveConfig("vivo", "iQOO", "approved_demo", 1)
        assertNotNull(iqooCfg)
    }

    @Test
    fun lifecycleCreateUpdateDedupeSwitchStaleAndIdempotentFinish() {
        val sm = AtomicProgressStateMachine()
        val k1 = AtomicTaskKey("host-a", 10L, "s1")
        val k2 = AtomicTaskKey("host-a", 10L, "s2")
        val staleKey = AtomicTaskKey("host-a", 9L, "s3")

        // Unselected task ignored.
        assertNull(sm.onProgress(k1, 1, 4, isSelectedActiveTask = false))
        assertFalse(sm.hasActive())

        // Create with determinate count.
        val created = sm.onProgress(k1, 1, 4, isSelectedActiveTask = true)!!
        assertNull(created.finishPrevious)
        assertEquals(AtomicProgressPolicy.OP_CREATE, created.current!!.operation)
        assertEquals("任务执行中 · 1/4", created.current!!.title)

        // Duplicate same count does not emit another update.
        assertNull(sm.onProgress(k1, 1, 4, isSelectedActiveTask = true))

        // Progress advance emits update.
        val updated = sm.onProgress(k1, 2, 4, isSelectedActiveTask = true)!!
        assertNull(updated.finishPrevious)
        assertEquals(AtomicProgressPolicy.OP_UPDATE, updated.current!!.operation)
        assertEquals("任务执行中 · 2/4", updated.current!!.title)

        // Stale generation callback rejected.
        assertNull(sm.onProgress(staleKey, 0, 2, isSelectedActiveTask = true))
        assertNull(sm.onFinish(expectedGen = 9L))
        assertEquals(k1, sm.activeKey())

        // Switching tasks finishes previous and creates new.
        val switched = sm.onProgress(k2, 0, 0, isSelectedActiveTask = true)!!
        assertNotNull(switched.finishPrevious)
        assertEquals(AtomicProgressPolicy.OP_FINISH, switched.finishPrevious!!.operation)
        assertEquals(AtomicProgressPolicy.OP_CREATE, switched.current!!.operation)
        assertEquals("任务执行中", switched.current!!.title)

        // Finish is idempotent.
        val finish1 = sm.onFinish(expectedGen = 10L)
        assertNotNull(finish1)
        assertEquals(AtomicProgressPolicy.OP_FINISH, finish1!!.operation)
        assertFalse(sm.hasActive())
        assertNull(sm.onFinish(expectedGen = 10L))
    }

    @Test
    fun noTotalOrInvalidCountsNormalizeSafely() {
        assertEquals(0 to 0, AtomicProgressPolicy.normalizeCounts(0, 0))
        assertEquals(0 to 0, AtomicProgressPolicy.normalizeCounts(5, 3))
        assertEquals(0 to 0, AtomicProgressPolicy.normalizeCounts(-1, 3))
        assertEquals(2 to 3, AtomicProgressPolicy.normalizeCounts(2, 3))
    }

    @Test
    fun decideHandlesStaleAfterFinishDuplicateFinishOnlyAndResetActiveOnly() {
        val sm = AtomicProgressStateMachine()
        val k1 = AtomicTaskKey("host-a", 10L, "s1")
        val k2 = AtomicTaskKey("host-a", 10L, "s2")
        val staleKey = AtomicTaskKey("host-a", 9L, "s1")

        // Create active atomic task.
        val create = sm.decide(k1, 1, 3, isSelectedActiveTask = true) as AtomicStepDecision.Emit
        assertEquals(AtomicProgressPolicy.OP_CREATE, create.current.operation)

        // Duplicate same count returns IgnoredDuplicate (do not overwrite with plain notification).
        assertEquals(AtomicStepDecision.IgnoredDuplicate, sm.decide(k1, 1, 3, isSelectedActiveTask = true))

        // Switch to non-selected task returns FinishOnly pointing at previousKey (k1).
        val finishOnly = sm.decide(k2, 0, 2, isSelectedActiveTask = false) as AtomicStepDecision.FinishOnly
        assertEquals(k1, finishOnly.previousKey)
        assertEquals(AtomicProgressPolicy.OP_FINISH, finishOnly.finishPrevious.operation)
        assertFalse(sm.hasActive())

        // Stale gen callback MUST STILL be dropped even AFTER finish.
        assertTrue(sm.isStaleGen(9L))
        assertEquals(AtomicStepDecision.IgnoredStale, sm.decide(staleKey, 0, 2, isSelectedActiveTask = true))
        assertNull(sm.onProgress(staleKey, 0, 2, isSelectedActiveTask = true))
        assertNull(sm.onFinish(expectedGen = 9L))

        // Task switch preserves previousKey for finishing original task (not new task).
        val reCreate = sm.decide(k1, 1, 3, isSelectedActiveTask = true) as AtomicStepDecision.Emit
        assertEquals(AtomicProgressPolicy.OP_CREATE, reCreate.current.operation)
        val switchEmit = sm.decide(k2, 0, 2, isSelectedActiveTask = true) as AtomicStepDecision.Emit
        assertEquals(k1, switchEmit.previousKey)
        assertEquals(AtomicProgressPolicy.OP_FINISH, switchEmit.finishPrevious!!.operation)

        // resetActiveOnly clears active state while retaining lastGen to keep dropping stale gen.
        sm.resetActiveOnly()
        assertFalse(sm.hasActive())
        assertTrue(sm.isStaleGen(9L))
        assertEquals(AtomicStepDecision.IgnoredStale, sm.decide(staleKey, 0, 2, isSelectedActiveTask = true))
        assertEquals(
            AtomicProgressPolicy.OP_CREATE,
            (sm.decide(k2, 1, 2, isSelectedActiveTask = true) as AtomicStepDecision.Emit).current.operation,
        )
    }

    @Test
    fun nonSelectedProgressAndOnFinishAdvanceLastGenEvenWhenInactive() {
        // Case 1: non-selected task on gen 11 while inactive advances lastGen -> blocks gen 10 and 0.
        val sm1 = AtomicProgressStateMachine()
        assertEquals(
            AtomicStepDecision.PlainOnly,
            sm1.decide(AtomicTaskKey("host-a", 11L, "s-bg"), 0, 0, isSelectedActiveTask = false),
        )
        assertTrue(sm1.isStaleGen(10L))
        assertTrue(sm1.isStaleGen(0L))
        assertEquals(
            AtomicStepDecision.IgnoredStale,
            sm1.decide(AtomicTaskKey("host-a", 10L, "s1"), 1, 2, isSelectedActiveTask = true),
        )
        assertEquals(
            AtomicStepDecision.IgnoredStale,
            sm1.decide(AtomicTaskKey("host-a", 0L, "s0"), 0, 0, isSelectedActiveTask = false),
        )
        val started11 = sm1.decide(AtomicTaskKey("host-a", 11L, "s1"), 1, 2, isSelectedActiveTask = true) as AtomicStepDecision.Emit
        assertEquals(AtomicProgressPolicy.OP_CREATE, started11.current.operation)

        // Case 2: onFinish(11) while inactive advances lastGen -> blocks gen 10 and 0, allows gen 11.
        val sm2 = AtomicProgressStateMachine()
        assertNull(sm2.onFinish(expectedGen = 11L))
        assertTrue(sm2.isStaleGen(10L))
        assertTrue(sm2.isStaleGen(0L))
        assertEquals(
            AtomicStepDecision.IgnoredStale,
            sm2.decide(AtomicTaskKey("host-a", 10L, "s1"), 1, 2, isSelectedActiveTask = true),
        )
        assertEquals(
            AtomicStepDecision.IgnoredStale,
            sm2.decide(AtomicTaskKey("host-a", 0L, "s0"), 0, 0, isSelectedActiveTask = false),
        )
        val restarted11 = sm2.decide(AtomicTaskKey("host-a", 11L, "s1"), 0, 0, isSelectedActiveTask = true) as AtomicStepDecision.Emit
        assertEquals(AtomicProgressPolicy.OP_CREATE, restarted11.current.operation)
    }
}
