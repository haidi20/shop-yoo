package id.warung.monitor.feature.order.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerSourceType

/**
 * The camera button must never open a picker the device cannot serve.
 *
 * The simulator has no camera, which is exactly the "capability missing"
 * case: the button has to explain itself instead of presenting a blank
 * controller or crashing.
 */
@OptIn(ExperimentalForeignApi::class)
class IosLogoPickerTest {

    @Test
    fun a_device_without_a_camera_reports_it_instead_of_opening_a_picker() {
        val available = UIImagePickerController.isSourceTypeAvailable(
            UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera,
        )
        // On a simulator this is false; on a real phone the test only proves
        // the probe itself does not crash.
        val errors = mutableListOf<String>()
        val picker = IosLogoPicker().apply { onError = { errors += it } }
        picker.takePhoto()
        if (!available) {
            assertEquals(
                listOf("Kamera tidak tersedia di perangkat ini. Pilih logo dari galeri."),
                errors,
            )
        } else {
            assertTrue(errors.isEmpty(), "a working camera must not report an error")
        }
    }

    @Test
    fun callbacks_start_empty_so_a_pick_before_composition_is_ignored() {
        val picker = IosLogoPicker()
        // Setting the callbacks is the composable's job; until then a stray
        // delegate callback must not throw.
        picker.onPicked(ByteArray(0))
        picker.onError("abaikan")
    }
}
