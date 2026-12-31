package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import id.warung.monitor.feature.order.data.IosLogoImage
import id.warung.monitor.feature.order.data.loadImageData
import id.warung.monitor.feature.order.domain.normalizePhoneTo62
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Contacts.CNContact
import platform.Contacts.CNContactFamilyNameKey
import platform.Contacts.CNContactGivenNameKey
import platform.Contacts.CNContactNicknameKey
import platform.Contacts.CNContactOrganizationNameKey
import platform.Contacts.CNContactPhoneNumbersKey
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNPhoneNumber
import platform.ContactsUI.CNContactPickerDelegateProtocol
import platform.ContactsUI.CNContactPickerViewController
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIImage
import platform.UIKit.UIImagePickerController
import platform.UIKit.UIImagePickerControllerDelegateProtocol
import platform.UIKit.UIImagePickerControllerOriginalImage
import platform.UIKit.UIImagePickerControllerSourceType
import platform.UIKit.UINavigationControllerDelegateProtocol
import platform.darwin.NSObject

/**
 * iOS pickers behind the shared order screen and store settings.
 *
 * Nothing here asks for a permission up front: `PHPickerViewController` and
 * `CNContactPickerViewController` run out of process, so the app receives only
 * the single photo or contact the cashier chose. The camera is the one
 * capability that needs an `Info.plist` sentence; on a device without a camera
 * (the simulator) the button reports why instead of opening a blank screen.
 */
internal class IosLogoPicker {

    /** Kept in sync by the composable, so a stale closure cannot drop a pick. */
    var onPicked: (ByteArray) -> Unit = {}
    var onError: (String) -> Unit = {}

    private val gallery = GalleryDelegate(this)
    private val camera = CameraDelegate(this)

    /** Opens the photo picker with exactly one image allowed. */
    fun pickGallery() {
        val controller = topViewController() ?: return
        val configuration = PHPickerConfiguration().apply {
            setFilter(PHPickerFilter.imagesFilter)
            setSelectionLimit(1)
        }
        val picker = PHPickerViewController(configuration).apply {
            delegate = gallery
        }
        controller.presentViewController(picker, animated = true, completion = null)
    }

    /** Opens the camera, or explains why this device has none. */
    fun takePhoto() {
        val available = UIImagePickerController.isSourceTypeAvailable(
            UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera,
        )
        if (!available) {
            onError("Kamera tidak tersedia di perangkat ini. Pilih logo dari galeri.")
            return
        }
        val controller = topViewController() ?: return
        val picker = UIImagePickerController().apply {
            sourceType = UIImagePickerControllerSourceType.UIImagePickerControllerSourceTypeCamera
            // The bindings type the property as UINavigationControllerDelegate,
            // so the delegate implements both protocols.
            delegate = camera
        }
        controller.presentViewController(picker, animated = true, completion = null)
    }

    /** Applies a picked image once the provider finishes loading it. */
    fun accept(image: UIImage) {
        val png = IosLogoImage.png(image)
        if (png != null) {
            onPicked(png)
        } else {
            onError("Foto logo tidak bisa dibaca. Coba foto lain.")
        }
    }
}

/** Receives one photo from `PHPickerViewController`. */
private class GalleryDelegate(
    private val pickerOwner: IosLogoPicker,
) : NSObject(), PHPickerViewControllerDelegateProtocol {

    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, completion = null)
        // An empty selection means the cashier cancelled; that is not an
        // error and must not raise a message over the settings screen.
        val result = didFinishPicking.firstOrNull() as? PHPickerResult ?: return
        result.itemProvider.loadImageData { data ->
            // The provider callback arrives off the main thread; the
            // downscale draws with UIKit, so hop back before touching it.
            id.warung.monitor.feature.order.data.dispatchOnMain {
                val image = data?.let { UIImage.imageWithData(it) }
                if (image == null) {
                    pickerOwner.onError("Foto logo tidak bisa dibaca. Coba foto lain.")
                } else {
                    pickerOwner.accept(image)
                }
            }
        }
    }
}

/** Receives the captured photo from `UIImagePickerController`. */
private class CameraDelegate(
    private val pickerOwner: IosLogoPicker,
) : NSObject(),
    UIImagePickerControllerDelegateProtocol,
    UINavigationControllerDelegateProtocol {

    override fun imagePickerController(
        picker: UIImagePickerController,
        didFinishPickingMediaWithInfo: Map<Any?, *>,
    ) {
        picker.dismissViewControllerAnimated(true, completion = null)
        val image = didFinishPickingMediaWithInfo[UIImagePickerControllerOriginalImage] as? UIImage
        if (image == null) {
            pickerOwner.onError("Foto logo tidak bisa dibaca. Coba foto lain.")
        } else {
            pickerOwner.accept(image)
        }
    }

    override fun imagePickerControllerDidCancel(picker: UIImagePickerController) {
        picker.dismissViewControllerAnimated(true, completion = null)
    }
}

/** Receives one contact from `CNContactPickerViewController`. */
private class ContactDelegate : NSObject(), CNContactPickerDelegateProtocol {

    /** Kept in sync by the composable, so a stale closure cannot drop a pick. */
    var onPicked: (name: String, phone: String) -> Unit = { _, _ -> }
    var onError: (String) -> Unit = {}

    override fun contactPicker(
        picker: CNContactPickerViewController,
        didSelectContact: CNContact,
    ) {
        picker.dismissViewControllerAnimated(true, completion = null)
        val (name, phone) = didSelectContact.nameAndPhone()
        if (phone.isEmpty()) {
            // The form still accepts a name-only customer, so the missing
            // number is reported without discarding the pick.
            onError("Kontak ini tidak punya nomor HP. Isi nomor manual.")
        }
        onPicked(name, phone)
    }

    override fun contactPickerDidCancel(picker: CNContactPickerViewController) {
        picker.dismissViewControllerAnimated(true, completion = null)
    }
}

/** Best display name: nickname, organization, then given + family name. */
@OptIn(ExperimentalForeignApi::class)
internal fun CNContact.nameAndPhone(): Pair<String, String> {
    val candidates = listOf(
        nickname(),
        organizationName(),
        "${givenName()} ${familyName()}".trim(),
    )
    val name = candidates.firstOrNull { it.isNotBlank() } ?: "Pelanggan"
    return name to firstPhoneNumber()
}

/** First phone number, normalized the same way Android does. */
@OptIn(ExperimentalForeignApi::class)
internal fun CNContact.firstPhoneNumber(): String {
    val labeled = phoneNumbers().firstOrNull() as? CNLabeledValue ?: return ""
    val number = labeled.value() as? CNPhoneNumber ?: return ""
    return normalizePhoneTo62(number.stringValue())
}

/**
 * Remembers the logo picker while composition lives.
 *
 * The picker is delegate-driven and the delegate has to outlive the modal, so
 * it is remembered per composition instead of created on every click. The
 * callbacks are refreshed on each recomposition because they close over the
 * current form state.
 */
@Composable
internal fun rememberIosLogoPicker(
    onPicked: (ByteArray) -> Unit,
    onError: (String) -> Unit,
): IosLogoPicker {
    val picker = remember { IosLogoPicker() }
    picker.onPicked = onPicked
    picker.onError = onError
    return picker
}

/** Remembers the contact picker and returns its click action. */
@Composable
internal fun rememberIosContactPicker(
    onPicked: (name: String, phone: String) -> Unit,
    onError: (String) -> Unit,
): () -> Unit {
    val delegate = remember { ContactDelegate() }
    delegate.onPicked = onPicked
    delegate.onError = onError
    return {
        // A null controller means no window is attached yet; presenting
        // would crash, so the click is simply ignored.
        topViewController()?.let { controller ->
            val picker = CNContactPickerViewController().apply {
                this.delegate = delegate
                // Only these keys are fetched into the returned contact, so a
                // huge address book card never has to be loaded whole.
                setDisplayedPropertyKeys(
                    listOf(
                        CNContactGivenNameKey,
                        CNContactFamilyNameKey,
                        CNContactNicknameKey,
                        CNContactOrganizationNameKey,
                        CNContactPhoneNumbersKey,
                    ),
                )
            }
            controller.presentViewController(picker, animated = true, completion = null)
        }
    }
}
