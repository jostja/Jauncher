package app.olauncher.helper

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telephony.PhoneNumberUtils
import androidx.core.content.ContextCompat
import java.util.Locale

/** A device contact with at least one phone number. [starred] is the device's favorite flag. */
data class Contact(
    val id: Long,
    val lookupKey: String, // stays the same when the contact is re-synced, unlike [id]
    val name: String,
    val starred: Boolean,
    val numberDigits: List<String> = emptyList(), // digits only, for searching by number
) {
    /**
     * True when [query] is a number (at least 3 digits, nothing but digits, spaces, + - / ( ))
     * found in one of the contact's numbers. A leading 0 also matches the international
     * form, so "0176…" finds "+49 176…".
     */
    fun matchesNumber(query: CharSequence): Boolean {
        if (query.any { !it.isDigit() && it !in " +-/()" }) return false
        val digits = query.filter { it.isDigit() }.toString()
        if (digits.length < 3) return false
        val national = digits.trimStart('0')
        val hasTrunkPrefix = national != digits && national.length >= 3
        return numberDigits.any { number ->
            // Without the 0, the rest must follow a 1–3 digit country code: 0176… -> 49 176…
            number.contains(digits) || (hasTrunkPrefix && number.indexOf(national) in 1..3)
        }
    }
}

/** [number] is dialed as stored; [display] is the same number in the local format. */
data class PhoneNumber(
    val number: String,
    val label: String,
    val isPrimary: Boolean,
) {
    val display: String = formatPhoneNumber(number)
}

// Contacts store numbers in mixed styles ("+4917…" next to "+49 176 …"); show them alike
private fun formatPhoneNumber(number: String): String =
    PhoneNumberUtils.formatNumber(number, Locale.getDefault().country) ?: number

/**
 * A call or chat another app (WhatsApp, Telegram, Signal…) added to the contact. Opening
 * [intent] starts it, the same way the system contacts app does.
 */
data class ContactAppAction(
    val appLabel: String,
    val summary: String,
    val mimeType: String,
    val isCall: Boolean,
    val intent: Intent,
) {
    /** "WhatsApp", or "WhatsApp · Video call" when the app offers more than one of this kind. */
    var label: String = appLabel
}

/** Reads and stars device contacts. Every call needs READ_CONTACTS; starring needs WRITE_CONTACTS. */
object ContactsHelper {

    fun hasReadPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED

    /** Contacts with a phone number, favorites first, then by name. */
    fun getContacts(context: Context): List<Contact> {
        if (!hasReadPermission(context)) return emptyList()
        // All numbers in one query, so the search can match them without a query per contact
        val numbersById = mutableMapOf<Long, MutableList<String>>()
        context.contentResolver.query(
            Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.NUMBER), null, null, null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val digits = cursor.getString(1)?.filter { it.isDigit() }.orEmpty()
                if (digits.isNotEmpty()) numbersById.getOrPut(cursor.getLong(0)) { mutableListOf() }.add(digits)
            }
        }
        val contacts = mutableListOf<Contact>()
        context.contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                ContactsContract.Contacts.STARRED,
                ContactsContract.Contacts.LOOKUP_KEY,
            ),
            "${ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1",
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)?.trim().orEmpty()
                if (name.isEmpty()) continue
                val id = cursor.getLong(0)
                contacts.add(
                    Contact(id, cursor.getString(3) ?: id.toString(), name, cursor.getInt(2) == 1, numbersById[id].orEmpty())
                )
            }
        }
        return contacts.sortedWith(compareByDescending<Contact> { it.starred }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /** The contact's numbers, primary first, without duplicates from linked accounts. */
    fun getPhoneNumbers(context: Context, contactId: Long): List<PhoneNumber> {
        if (!hasReadPermission(context)) return emptyList()
        val numbers = mutableListOf<PhoneNumber>()
        context.contentResolver.query(
            Phone.CONTENT_URI,
            arrayOf(Phone.NUMBER, Phone.NORMALIZED_NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY),
            "${Phone.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            val seen = mutableSetOf<String>()
            while (cursor.moveToNext()) {
                val number = cursor.getString(0)?.trim().orEmpty()
                if (number.isEmpty()) continue
                val key = cursor.getString(1) ?: number.filter { it.isDigit() || it == '+' }
                if (!seen.add(key)) continue
                val label = Phone.getTypeLabel(context.resources, cursor.getInt(2), cursor.getString(3)).toString()
                numbers.add(PhoneNumber(number, label, cursor.getInt(4) == 1))
            }
        }
        return numbers.sortedByDescending { it.isPrimary }
    }

    /**
     * Calls and chats other apps put on this contact. Those apps sync their own rows into the
     * contact with a custom type (for example vnd.com.whatsapp.voip.call), so any messenger that
     * does this shows up without being listed here.
     */
    fun getAppActions(context: Context, contactId: Long): List<ContactAppAction> {
        if (!hasReadPermission(context)) return emptyList()
        val pm = context.packageManager
        val actions = mutableListOf<ContactAppAction>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA3),
            "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} LIKE 'vnd.android.cursor.item/vnd.%'",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            val seen = mutableSetOf<String>()
            while (cursor.moveToNext()) {
                val mimeType = cursor.getString(1) ?: continue
                val summary = cursor.getString(2)?.trim().orEmpty()
                // Linked accounts repeat the same row; profile rows without a summary are not actions
                if (summary.isEmpty() || !seen.add("$mimeType|$summary")) continue
                val uri: Uri = ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, cursor.getLong(0))
                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val app = pm.resolveActivity(intent, 0) ?: continue
                actions.add(
                    ContactAppAction(
                        appLabel = app.loadLabel(pm).toString(),
                        summary = summary,
                        mimeType = mimeType,
                        isCall = isCallType(mimeType, summary),
                        intent = intent,
                    )
                )
            }
        }
        actions.forEach { action ->
            val sameAppAndKind = actions.count { it.appLabel == action.appLabel && it.isCall == action.isCall }
            if (sameAppAndKind > 1) action.label = "${action.appLabel} · ${withoutNumber(action.summary)}"
        }
        return actions.sortedWith(compareBy({ it.appLabel }, { it.summary }))
    }

    // "Video call +49 176 1234567" -> "Video call"; the number is already on the page
    private fun withoutNumber(summary: String): String =
        summary.replace(Regex("""\s*\+?\d[\d\s\-()/.]{4,}$"""), "").trim().ifEmpty { summary }

    private fun isCallType(mimeType: String, summary: String): Boolean {
        val type = mimeType.lowercase()
        return "call" in type || "voip" in type || "video" in type ||
            summary.lowercase().let { "call" in it || "anruf" in it }
    }

    /** Sets the device's favorite flag, which other contact apps show too. */
    fun setStarred(context: Context, contactId: Long, starred: Boolean): Boolean = try {
        val values = ContentValues().apply { put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0) }
        context.contentResolver.update(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId),
            values, null, null,
        ) > 0
    } catch (e: Exception) {
        e.printStackTrace()
        false
    }

    fun callIntent(number: String, direct: Boolean): Intent =
        Intent(if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun smsIntent(number: String): Intent =
        Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
