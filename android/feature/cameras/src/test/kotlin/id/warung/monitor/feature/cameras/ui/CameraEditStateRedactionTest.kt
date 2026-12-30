package id.warung.monitor.feature.cameras.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraEditStateRedactionTest {

    @Test
    fun the_typed_password_never_appears_in_the_edit_state_string() {
        val draft = CameraEditState(
            cameraId = null,
            label = "Kamera dapur",
            sourceType = CameraSourceType.Rtsp,
            host = "192.168.1.10",
            port = "554",
            streamPath = "/stream",
            username = "admin",
            password = "rahasia123",
        )

        val text = draft.toString()

        assertFalse("password leaked: $text", text.contains("rahasia123"))
        assertTrue(text, text.contains("***"))
        assertTrue(text, text.contains("Kamera dapur"))
    }
}
