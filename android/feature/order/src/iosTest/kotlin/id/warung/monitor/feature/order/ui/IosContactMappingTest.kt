package id.warung.monitor.feature.order.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Contacts.CNLabeledValue
import platform.Contacts.CNMutableContact
import platform.Contacts.CNPhoneNumber

/**
 * Maps a picked iOS contact onto the shared form fields.
 *
 * `CNContact` cannot be built by hand, but `CNMutableContact` can; this keeps
 * the name priority and phone normalization testable without asking for the
 * contacts permission or touching a real address book.
 */
@OptIn(ExperimentalForeignApi::class)
class IosContactMappingTest {

    @Test
    fun nickname_wins_over_the_full_name() {
        val contact = CNMutableContact().apply {
            setNickname("Ani")
            setGivenName("Anissa")
            setFamilyName("Rahma")
            setPhoneNumbers(listOf(labeled("0812-3456-7890")))
        }
        val (name, phone) = contact.nameAndPhone()
        assertEquals("Ani", name)
        assertEquals("6281234567890", phone)
    }

    @Test
    fun a_shop_without_a_person_name_falls_back_to_the_organization() {
        val contact = CNMutableContact().apply {
            setOrganizationName("Warung Pempek")
            setPhoneNumbers(listOf(labeled("+62 811 2222 3333")))
        }
        val (name, phone) = contact.nameAndPhone()
        assertEquals("Warung Pempek", name)
        assertEquals("6281122223333", phone)
    }

    @Test
    fun given_and_family_name_are_joined_and_the_prefix_is_normalized() {
        val contact = CNMutableContact().apply {
            setGivenName("Budi")
            setFamilyName("Santoso")
            setPhoneNumbers(listOf(labeled("+62 857 1111 2222")))
        }
        val (name, phone) = contact.nameAndPhone()
        assertEquals("Budi Santoso", name)
        assertEquals("6285711112222", phone)
    }

    @Test
    fun a_contact_without_a_name_or_number_still_yields_a_safe_pair() {
        val contact = CNMutableContact()
        val (name, phone) = contact.nameAndPhone()
        assertEquals("Pelanggan", name)
        assertTrue(phone.isEmpty())
    }

    @Test
    fun the_first_phone_number_is_the_one_used() {
        val contact = CNMutableContact().apply {
            setGivenName("Citra")
            setPhoneNumbers(
                listOf(
                    labeled("0811 000 111"),
                    labeled("0812 000 222"),
                ),
            )
        }
        assertEquals("62811000111", contact.firstPhoneNumber())
    }

    private fun labeled(number: String): CNLabeledValue {
        val phone = CNPhoneNumber.phoneNumberWithStringValue(number)
        checkNotNull(phone)
        return CNLabeledValue(label = null, value = phone)
    }
}
