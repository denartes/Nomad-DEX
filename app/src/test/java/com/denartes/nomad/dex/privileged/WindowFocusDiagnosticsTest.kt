package com.denartes.nomad.dex.privileged

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowFocusDiagnosticsTest {
    @Test
    fun keepsDisplayContextAndFocusFields() {
        assertTrue(WindowFocusDiagnostics.relevant("  Display: mDisplayId=0"))
        assertTrue(WindowFocusDiagnostics.relevant("  DisplayContent{123 displayId=2}"))
        assertTrue(WindowFocusDiagnostics.relevant("    mCurrentFocus=Window{viewer}"))
        assertTrue(WindowFocusDiagnostics.relevant("    mFocusedWindow=Window{desktop}"))
        assertTrue(WindowFocusDiagnostics.relevant("    mFocusedApp=ActivityRecord{desktop}"))
        assertTrue(WindowFocusDiagnostics.relevant("  mTopFocusedDisplayId=2"))
        assertFalse(WindowFocusDiagnostics.relevant("    unrelated window information"))
    }
}
