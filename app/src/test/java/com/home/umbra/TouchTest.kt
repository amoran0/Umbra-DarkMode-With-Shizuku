package com.home.umbra

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchTest {
    private val app = "  1: name='7f23ec3 com.example/.Main', displayId=0, inputConfig=0x0, alpha=1.00"
    private fun layer(config: String) = "$app\n  0: name='[BBQ] Umbra#231237#231238', displayId=0, $config, alpha=1.00"

    @Test fun seesALayerThatIsNotTrusted() = assertTrue(blocksTouches(layer("inputConfig=NO_INPUT_CHANNEL"), "Umbra#"))

    @Test fun acceptsATrustedLayer() {
        assertFalse(blocksTouches(layer("inputConfig=NO_INPUT_CHANNEL | TRUSTED_OVERLAY"), "Umbra#"))
        assertFalse(blocksTouches(layer("trustedOverlay=true"), "Umbra#")) // Android 12
    }

    @Test fun leavesOtherWindowsOut() = assertFalse(blocksTouches(app, "Umbra#"))
}
