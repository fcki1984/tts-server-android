package com.github.jing332.tts.synthesizer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandbyRetryTest {

    @Test
    fun switchesToStandbyOnlyAfterConfiguredRetries() {
        // toggleTry = 1: retry primary once (retries=0 -> false), then switch on retries=1
        assertFalse(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 1, retries = 0))
        assertTrue(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 1, retries = 1))
        assertTrue(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 1, retries = 2))

        // toggleTry = 2: retry primary twice (retries=0,1 -> false), then switch on retries=2
        assertFalse(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 2, retries = 0))
        assertFalse(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 2, retries = 1))
        assertTrue(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 2, retries = 2))

        // toggleTry = 0: switch immediately on first failure
        assertTrue(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = 0, retries = 0))

        // No standby configured or negative toggleTry -> never switch
        assertFalse(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = false, toggleTry = 0, retries = 5))
        assertFalse(AbstractMixSynthesizer.shouldSwitchToStandby(hasStandby = true, toggleTry = -1, retries = 5))
    }
}
