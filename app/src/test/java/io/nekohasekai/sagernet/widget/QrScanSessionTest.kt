package io.nekohasekai.sagernet.widget

import org.junit.Assert.*
import org.junit.Test

class QrScanSessionTest {
    @Test fun pickerAndCameraCannotClaimSameSession() {
        val s = QrScanSession()
        assertTrue(s.openPicker())
        assertFalse(s.acceptCamera())
        assertTrue(s.acceptGallery())
        assertFalse(s.acceptGallery())
        assertFalse(s.cancelPicker())
        assertFalse(s.acceptCamera())
        s.close()
        assertFalse(s.openPicker())
        assertFalse(s.retry())
    }

    @Test fun canceledPickerAndRestoredPickerAreDistinctFromImport() {
        val s = QrScanSession(pickerPending = true)
        assertFalse(s.acceptCamera())
        assertTrue(s.cancelPicker())
        assertTrue(s.acceptCamera())
        assertFalse(s.acceptGallery())
        assertFalse(s.cancelPicker())
    }

    @Test fun failedScanNeedsExplicitRetry() {
        val s = QrScanSession()
        assertTrue(s.acceptCamera())
        assertTrue(s.fail())
        assertFalse(s.acceptCamera())
        assertFalse(s.openPicker())
        assertTrue(s.retry())
        assertTrue(s.openPicker())
        assertTrue(s.acceptGallery())
        s.close()
        assertEquals(QrScanSession.State.CLOSED, s.current)
    }
}
