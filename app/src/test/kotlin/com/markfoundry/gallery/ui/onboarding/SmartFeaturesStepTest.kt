package com.markfoundry.gallery.ui.onboarding

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.MonotonicFrameClock
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelConsent
import com.markfoundry.gallery.ml.SetupAnswer
import com.markfoundry.gallery.ml.SmartSetup
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartFeaturesStepTest {
    private companion object {
        const val FRAME_NS = 16_000_000L
    }

    @Test
    fun aTapBeforeTheEntranceIsOverIsIgnored() = runBlocking {
        val items = List(3) { Animatable(0f) }
        assertFalse("nothing has moved yet", SmartStepMotion.finished(items))
        items[0].snapTo(1f)
        items[1].snapTo(1f)
        items[2].snapTo(0.6f)
        assertFalse("one is not at its end", SmartStepMotion.finished(items))
        // A bouncy spring passes 1 several times before it settles: it is not finished while it still moves.
        val saidWhileMoving = mutableListOf<Boolean>()
        var passedOne = false
        val clock = object : MonotonicFrameClock {
            var now = 0L
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                now += FRAME_NS
                saidWhileMoving += SmartStepMotion.finished(items)
                if (items[2].value > 1f) passedOne = true
                return onFrame(now)
            }
        }
        withContext(clock) { items[2].animateTo(1f, spring(dampingRatio = 0.2f, stiffness = 400f)) }
        assertTrue("the spring did pass its end on the way", passedOne)
        assertFalse("never finished while moving", saidWhileMoving.any { it })
        assertTrue("all at the end and none moving", SmartStepMotion.finished(items))
        // A step that is not played again (after a rotation) starts at the end.
        assertTrue(SmartStepMotion.finished(List(3) { Animatable(1f) }))
    }

    @Test
    fun backMeansNotNowAndAllowsAndQueuesNothing() {
        assertEquals(SetupAnswer.NOT_NOW, SmartStepAnswers.BACK)
        val plan = SmartSetup.plan(SmartStepAnswers.BACK, ModelCatalog.all) { false }
        assertEquals("no consent is written", ModelConsent(), plan.consent(ModelConsent()))
        assertTrue("nothing is queued", plan.enqueue.isEmpty())
        assertTrue("the question is over", plan.settings(com.markfoundry.gallery.settings.AppSettings()).smartFeaturesAsked)
    }

    @Test
    fun theGateGivesBackToTheScreenAsTheOneMeaningAndBothButtonsWaitForTheEntrance() {
        val source = File("src/main/kotlin/com/markfoundry/gallery/ui/onboarding/SmartFeaturesStep.kt").readText()
        assertTrue("Back goes through the mapping", source.contains("BackHandler { answer(SmartStepAnswers.BACK) }"))
        assertFalse("no button answers around the entrance guard", source.contains("onClick = { onAnswer("))
        assertTrue("the guard reads both parts of the entrance", source.contains("if (SmartStepMotion.finished(art) && SmartStepMotion.finished(text)) onAnswer(a)"))
    }
}
