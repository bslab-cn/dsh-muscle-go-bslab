package com.bslab.dshmuscle.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SpeechAndSoundTest {
    @Test
    fun sameKeyRestartIgnoresLateCallbacksFromPreviousSession() {
        val tracker = TtsUtteranceTracker()
        var firstDoneCalls = 0
        var secondDoneCalls = 0

        val first = tracker.startSession("driving-denied", chunkCount = 2) {
            firstDoneCalls++
        }
        val second = tracker.startSession("driving-denied", chunkCount = 2) {
            secondDoneCalls++
        }

        assertNotEquals(first.seq, second.seq)
        assertNotEquals(first.prefix, second.prefix)
        assertTrue(second.seq > first.seq)

        // 旧播报晚到的 onStop / onError / onDone 必须全部忽略，不能误杀新播报或提前释放焦点
        assertNull(tracker.onUtteranceTerminated(first.utteranceIds[0]))
        assertNull(tracker.onUtteranceTerminated(first.finalUtteranceId))
        assertNull(tracker.onUtteranceDone(first.utteranceIds[0]))
        assertNull(tracker.onUtteranceDone(first.finalUtteranceId))
        assertEquals("driving-denied", tracker.activeKey())
        assertTrue(tracker.isActiveSeq(second.seq))
        assertEquals(0, firstDoneCalls)
        assertEquals(0, secondDoneCalls)

        // 新播报正常完成才释放焦点并回调 second.onDone
        val completion = tracker.onUtteranceDone(second.finalUtteranceId)
        assertNotNull(completion)
        assertEquals(second.seq, completion!!.seq)
        assertEquals("driving-denied", completion.key)
        assertTrue(completion.releaseFocus)
        completion.onDone?.invoke()

        assertNull(tracker.activeKey())
        assertEquals(0, firstDoneCalls)
        assertEquals(1, secondDoneCalls)
    }

    @Test
    fun multiChunkOnlyReleasesFocusAndCallsOnDoneOnFinalChunk() {
        val tracker = TtsUtteranceTracker()
        var doneCalls = 0
        val session = tracker.startSession("driving-brief", chunkCount = 3) {
            doneCalls++
        }

        assertEquals(3, session.utteranceIds.size)
        assertEquals(session.utteranceIds.last(), session.finalUtteranceId)

        // 第 0、1 片完成不能提前释放焦点或触发 onDone
        assertNull(tracker.onUtteranceDone(session.utteranceIds[0]))
        assertTrue(tracker.isActiveSeq(session.seq))
        assertNull(tracker.onUtteranceDone(session.utteranceIds[1]))
        assertTrue(tracker.isActiveSeq(session.seq))
        assertEquals(0, doneCalls)

        // 第 2 片（末片）完成才释放焦点并触发 onDone
        val completion = tracker.onUtteranceDone(session.finalUtteranceId)
        assertNotNull(completion)
        assertTrue(completion!!.releaseFocus)
        completion.onDone?.invoke()
        assertEquals(1, doneCalls)
        assertNull(tracker.activeKey())

        // 重复回调末片不再重复释放或回调
        assertNull(tracker.onUtteranceDone(session.finalUtteranceId))
        assertEquals(1, doneCalls)
    }

    @Test
    fun multiChunkTerminatedOnFirstChunkImmediatelyReleasesFocusWithoutOnDone() {
        val tracker = TtsUtteranceTracker()
        var doneCalls = 0
        val session = tracker.startSession("long-reply", chunkCount = 4) {
            doneCalls++
        }

        val terminated = tracker.onUtteranceTerminated(session.utteranceIds[0])
        assertNotNull(terminated)
        assertEquals(session.seq, terminated!!.seq)
        assertEquals("long-reply", terminated.key)
        assertTrue(terminated.releaseFocus)
        assertNull(tracker.activeKey())
        assertFalse(tracker.isActiveSeq(session.seq))
        assertEquals(0, doneCalls)

        // 后续分片晚到回调也必须忽略
        assertNull(tracker.onUtteranceDone(session.finalUtteranceId))
        assertNull(tracker.onUtteranceTerminated(session.utteranceIds[1]))
        assertEquals(0, doneCalls)
    }

    @Test
    fun stopCurrentClearsPendingAndBumpsSequenceBarrier() {
        val tracker = TtsUtteranceTracker()
        val pending = tracker.queuePending("driving-sent", "已发送")
        assertEquals("driving-sent", tracker.activeKey())

        assertTrue(tracker.stopCurrent())
        assertNull(tracker.activeKey())
        assertNull(tracker.consumePending())
        assertTrue(tracker.currentSeq() > pending.seq)
        assertFalse(tracker.stopCurrent())

        // 初始化未完成前多次触发 speakDirect 只保留最后一条
        val first = tracker.queuePending("k1", "旧内容")
        val second = tracker.queuePending("k2", "新内容")
        assertTrue(second.seq > first.seq)
        val consumed = tracker.consumePending()
        assertNotNull(consumed)
        assertEquals("k2", consumed!!.key)
        assertEquals("新内容", consumed.text)
        assertNull(tracker.consumePending())
    }

    @Test
    fun concurrentSameKeyRestartsOnlyCompleteLatestSessionOnce() {
        val tracker = TtsUtteranceTracker()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val rounds = 200
            for (round in 1..rounds) {
                val startLatch = CountDownLatch(1)
                val staleSession = tracker.startSession("driving-sent", chunkCount = 2)
                val latestSession = tracker.startSession("driving-sent", chunkCount = 2)
                val latestCompleted = AtomicInteger(0)

                val tasks = listOf(
                    Runnable {
                        startLatch.await()
                        assertNull(tracker.onUtteranceTerminated(staleSession.utteranceIds[0]))
                    },
                    Runnable {
                        startLatch.await()
                        assertNull(tracker.onUtteranceDone(staleSession.finalUtteranceId))
                    },
                    Runnable {
                        startLatch.await()
                        assertNull(tracker.onUtteranceDone(latestSession.utteranceIds[0]))
                    },
                    Runnable {
                        startLatch.await()
                        if (tracker.onUtteranceDone(latestSession.finalUtteranceId) != null) {
                            latestCompleted.incrementAndGet()
                        }
                    },
                )
                val doneLatch = CountDownLatch(tasks.size)
                tasks.forEach { task ->
                    pool.execute {
                        try {
                            task.run()
                        } finally {
                            doneLatch.countDown()
                        }
                    }
                }
                startLatch.countDown()
                assertTrue("round $round timed out", doneLatch.await(5, TimeUnit.SECONDS))
                assertEquals("round $round should complete latest once", 1, latestCompleted.get())
                assertNull("round $round should leave tracker idle", tracker.activeKey())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun splitTextForTtsPrefersChinesePunctuationAndLosesNoCharacters() {
        assertTrue(splitTextForTts("   ", maxChunkChars = 10).isEmpty())

        val short = "你好，世界。"
        assertEquals(listOf(short), splitTextForTts(short, maxChunkChars = 20))

        val multiSentence = "第一句汇报项目进度。第二句说明审批风险，还有第三句；最后一句收尾！\n附录编号1234567890"
        val chunks = splitTextForTts(multiSentence, maxChunkChars = 16)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.length <= 16 })
        assertEquals(multiSentence, chunks.joinToString(""))
        // 优先在句号/分号/感叹号/换行等自然停顿处断开
        assertEquals("第一句汇报项目进度。", chunks[0])
        assertTrue(chunks[1].endsWith("；"))

        // 单段超长无标点时硬切且不丢字
        val longDigits = "1234567890".repeat(5)
        val hardSplit = splitTextForTts(longDigits, maxChunkChars = 18)
        assertEquals(listOf(18, 18, 14), hardSplit.map { it.length })
        assertEquals(longDigits, hardSplit.joinToString(""))

        // 不拆分 \r\n
        val crlf = "第一段文字内容。\r\n第二段文字内容比较长"
        val crlfChunks = splitTextForTts(crlf, maxChunkChars = 12)
        assertEquals(crlf, crlfChunks.joinToString(""))
        assertFalse(crlfChunks.any { it.endsWith("\r") })
    }
}
