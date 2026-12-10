package ai.fonado.android.model

import java.net.URI

data class AddressBookStatus(
    val enabled: Boolean = false,
    val configured: Boolean = false,
    val resolveIncoming: Boolean = false
)

data class AddressBookResult(val contacts: List<AddressBookContact>, val truncated: Boolean)

data class AddressBookContact(
    val id: String,
    val name: String,
    val email: String,
    val company: String,
    val phones: List<ContactNumber>,
    val firstName: String = "",
    val lastName: String = "",
    val position: String = "",
    val street: String = "",
    val street2: String = "",
    val city: String = "",
    val postalCode: String = "",
    val countryCode: String = "",
    val website: String = "",
    val thumbnail: String? = null
) {
    val cardName: String
        get() {
            val personName = listOf(firstName.trim(), lastName.trim()).filter(String::isNotEmpty).joinToString(" ")
            if (personName.isNotEmpty()) return personName
            val title = name.trim()
            val organization = company.trim()
            val prefix = "$organization,"
            if (organization.isNotEmpty() && title.startsWith(prefix, ignoreCase = true)) {
                return title.drop(prefix.length).trim().ifEmpty { title }
            }
            return title.ifEmpty { organization.ifEmpty { "Kontakt" } }
        }

    val cardCompany: String get() = company.trim().takeUnless { it.equals(cardName, ignoreCase = true) }.orEmpty()
    val addressLines: List<String>
        get() = listOf(street, street2, listOf(postalCode, city).filter(String::isNotBlank).joinToString(" "), countryCode)
            .filter(String::isNotBlank)

    val websiteUri: URI?
        get() = runCatching { URI(website) }.getOrNull()?.takeIf {
            it.scheme?.lowercase() in listOf("https", "http") && !it.host.isNullOrBlank() && it.userInfo == null
        }

    val emailUri: String?
        get() {
            val recipient = email.trim(' ', '\t')
            val bytes = recipient.toByteArray(Charsets.UTF_8)
            if (bytes.size > 254 || !mailbox.matches(recipient)) return null
            val encoded = buildString(bytes.size) {
                for (byte in bytes) {
                    val character = byte.toInt().and(0xff).toChar()
                    if (character in 'A'..'Z' || character in 'a'..'z' || character in '0'..'9' || character in "-._~@") {
                        append(character)
                    } else {
                        append('%')
                        append(hex[character.code / 16])
                        append(hex[character.code % 16])
                    }
                }
            }
            return "mailto:$encoded"
        }

    companion object {
        private const val hex = "0123456789ABCDEF"
        private const val atom = "[\\p{L}\\p{M}\\p{N}!#\\$%&'*+/=?^_`{|}~-]+"
        private const val domain = "[\\p{L}\\p{N}](?:[\\p{L}\\p{M}\\p{N}-]{0,61}[\\p{L}\\p{M}\\p{N}])?"
        private val mailbox = Regex("$atom(?:\\.$atom)*@$domain(?:\\.$domain)*")
    }
}

interface AddressBookDirectory {
    suspend fun addressBookStatus(userId: String, tenantId: String): AddressBookStatus
    suspend fun searchAddressBook(userId: String, tenantId: String, query: String): AddressBookResult
}
