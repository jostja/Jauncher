package app.olauncher.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.databinding.AdapterContactBinding
import app.olauncher.databinding.FragmentContactsBinding
import app.olauncher.helper.Contact
import app.olauncher.helper.ContactAppAction
import app.olauncher.helper.ContactsHelper
import app.olauncher.helper.PhoneNumber
import app.olauncher.helper.appLabelMatches
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.hideKeyboard
import app.olauncher.helper.showKeyboard
import app.olauncher.helper.showPopupMenu
import app.olauncher.helper.showToast
import app.olauncher.listener.OnSwipeTouchListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Contact search like the app list: favorites on top, a short line, then everyone else; a
 * search with one match opens that contact. The contact page shows the numbers with call and
 * chat; a tap uses the phone and SMS apps, a long press offers the apps linked to the contact.
 */
class ContactsFragment : BaseFragment() {

    private var _binding: FragmentContactsBinding? = null
    private val binding get() = _binding!!
    private lateinit var prefs: Prefs
    private val adapter = ContactsAdapter()

    private var contacts: List<Contact> = emptyList()
    private var autoOpenedQuery: String? = null

    // The contact page
    private var contact: Contact? = null
    private var numbers: List<PhoneNumber> = emptyList()
    private var appActions: List<ContactAppAction> = emptyList()
    private var selectedNumber = 0

    private var onPermissionResult: (Boolean) -> Unit = {}
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { onPermissionResult(it) }

    private val closePageOnBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeContactPage()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentContactsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, closePageOnBack)

        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) binding.search.hideKeyboard()
            }
        })
        binding.search.findViewById<TextView>(R.id.search_src_text)?.gravity = alignment
        initSearch()
        initContactPage()

        if (ContactsHelper.hasReadPermission(requireContext())) loadContacts()
        else requestPermission(Manifest.permission.READ_CONTACTS) { granted ->
            if (granted) loadContacts()
            else {
                requireContext().showToast(getString(R.string.contacts_permission_needed), Toast.LENGTH_LONG)
                close()
            }
        }
    }

    private fun requestPermission(permission: String, onResult: (Boolean) -> Unit) {
        onPermissionResult = onResult
        permissionLauncher.launch(permission)
    }

    private fun loadContacts() {
        viewLifecycleOwner.lifecycleScope.launch {
            contacts = withContext(Dispatchers.IO) { ContactsHelper.getContacts(requireContext()) }
            if (_binding != null) filter(binding.search.query?.toString().orEmpty())
        }
    }

    private fun initSearch() {
        binding.search.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                matching(query.orEmpty()).firstOrNull()?.let { openContactPage(it) }
                return true
            }

            override fun onQueryTextChange(newText: String): Boolean {
                filter(newText)
                return true
            }
        })
    }

    private fun matching(query: String): List<Contact> =
        if (query.isBlank()) contacts else contacts.filter { appLabelMatches(it.name, query) || it.matchesNumber(query) }

    private fun filter(query: String) {
        val matches = matching(query)
        val favorites = matches.filter { it.starred }
        val others = matches.filterNot { it.starred }
        adapter.submit(buildList {
            favorites.forEach { add(ContactItem.Entry(it)) }
            if (favorites.isNotEmpty() && others.isNotEmpty()) add(ContactItem.Divider)
            others.forEach { add(ContactItem.Entry(it)) }
        })

        // Like the app list: one match opens it, once per query; a leading space turns this off
        if (query.isNotBlank() && !query.startsWith(" ") && matches.size == 1 && query != autoOpenedQuery) {
            autoOpenedQuery = query
            openContactPage(matches[0])
        }
    }

    // ---- Contact page ----

    // Search and contact page line up like the app list
    private val alignment get() = prefs.appLabelAlignment

    @SuppressLint("ClickableViewAccessibility")
    private fun initContactPage() = with(binding) {
        contactPage.gravity = alignment
        contactNameRow.setOnLongClickListener {
            toggleFavorite()
            true
        }
        contactCall.setOnClickListener { runDefault(isCall = true) }
        contactChat.setOnClickListener { runDefault(isCall = false) }
        contactCall.setOnLongClickListener {
            showActionMenu(it, isCall = true)
            true
        }
        contactChat.setOnLongClickListener {
            showActionMenu(it, isCall = false)
            true
        }
        contactPage.setOnTouchListener(object : OnSwipeTouchListener(requireContext()) {
            override fun onSwipeRight() = runDefault(isCall = true)
            override fun onSwipeLeft() = runDefault(isCall = false)
            override fun onSwipeDown() = closeContactPage()
        })
    }

    private fun openContactPage(contact: Contact) {
        this.contact = contact
        selectedNumber = 0
        binding.search.hideKeyboard()
        binding.contactName.text = contact.name
        binding.contactStar.isVisible = contact.starred
        binding.contactNumbers.removeAllViews()
        appActions = emptyList()
        showDefaults()
        // The background is a see-through shade, so hide the search instead of covering it
        binding.contactSearchLayout.isInvisible = true
        binding.contactPage.isVisible = true
        closePageOnBack.isEnabled = true

        viewLifecycleOwner.lifecycleScope.launch {
            val context = requireContext()
            val (loadedNumbers, loadedActions) = withContext(Dispatchers.IO) {
                ContactsHelper.getPhoneNumbers(context, contact.id) to ContactsHelper.getAppActions(context, contact.id)
            }
            if (_binding == null || this@ContactsFragment.contact != contact) return@launch
            numbers = loadedNumbers
            appActions = loadedActions
            showNumbers()
            showDefaults()
        }
    }

    private fun closeContactPage() {
        contact = null
        numbers = emptyList()
        appActions = emptyList()
        binding.contactPage.isVisible = false
        binding.contactSearchLayout.isInvisible = false
        closePageOnBack.isEnabled = false
        binding.search.showKeyboard(prefs.autoShowKeyboard)
    }

    private fun showNumbers() {
        val container = binding.contactNumbers
        container.removeAllViews()
        val several = numbers.size > 1
        val labelColor = requireContext().getColorFromAttr(R.attr.primaryColorTrans50)
        numbers.forEachIndexed { index, phone ->
            // The launcher's light font like the name; the label dimmed, as in the calendar widget
            container.addView(TextView(requireContext(), null, 0, R.style.TextLarge).apply {
                val row = getString(R.string.contact_number_row, phone.display, phone.label)
                text = SpannableString(row).apply {
                    val start = row.length - phone.label.length
                    setSpan(ForegroundColorSpan(labelColor), start, row.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                setPadding(0, 4.dpToPx(), 0, 4.dpToPx())
                gravity = alignment
                alpha = if (!several || index == selectedNumber) 1f else 0.45f
                if (several) setOnClickListener {
                    selectedNumber = index
                    showNumbers()
                }
            })
        }
    }

    private fun currentNumber(): String? = numbers.getOrNull(selectedNumber)?.number

    private fun toggleFavorite() {
        val current = contact ?: return
        if (!ContactsHelper.hasWritePermission(requireContext())) {
            requestPermission(Manifest.permission.WRITE_CONTACTS) { granted ->
                if (granted) toggleFavorite()
                else requireContext().showToast(getString(R.string.contacts_write_permission_needed), Toast.LENGTH_LONG)
            }
            return
        }
        val starred = !current.starred
        if (!ContactsHelper.setStarred(requireContext(), current.id, starred)) {
            requireContext().showToast(getString(R.string.contact_favorite_failed))
            return
        }
        val updated = current.copy(starred = starred)
        contact = updated
        binding.contactStar.isVisible = starred
        requireContext().showToast(getString(if (starred) R.string.contact_favorite_added else R.string.contact_favorite_removed))
        contacts = contacts.map { if (it.id == updated.id) updated else it }
            .sortedWith(compareByDescending<Contact> { it.starred }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        filter(binding.search.query?.toString().orEmpty())
    }

    private fun callWithPhone() {
        val number = currentNumber() ?: return
        if (ContactsHelper.hasCallPermission(requireContext())) {
            startAction(ContactsHelper.callIntent(number, direct = true))
            return
        }
        // Without the permission the dialer opens with the number filled in
        requestPermission(Manifest.permission.CALL_PHONE) { granted ->
            startAction(ContactsHelper.callIntent(number, direct = granted))
        }
    }

    private fun chatWithSms() {
        val number = currentNumber() ?: return
        startAction(ContactsHelper.smsIntent(number))
    }

    // ---- Defaults: per contact, which app a tap or swipe on Call / Chat uses ----

    private fun actionsOfKind(isCall: Boolean) = appActions.filter { it.isCall == isCall }

    /** The saved app for this contact, or null for the phone / SMS app (also when it's gone). */
    private fun defaultAction(isCall: Boolean): ContactAppAction? {
        val saved = prefs.getContactDefault(contact?.lookupKey ?: return null, isCall)
        return if (saved.isEmpty()) null else actionsOfKind(isCall).firstOrNull { it.mimeType == saved }
    }

    private fun runDefault(isCall: Boolean) {
        val action = defaultAction(isCall)
        when {
            action != null -> startAction(action.intent)
            isCall -> callWithPhone()
            else -> chatWithSms()
        }
    }

    /** "Call  WhatsApp", with the default dimmed like a number's label; plain when there's no choice. */
    private fun showDefaults() {
        val labelColor = requireContext().getColorFromAttr(R.attr.primaryColorTrans50)
        for (isCall in listOf(true, false)) {
            val view = if (isCall) binding.contactCall else binding.contactChat
            val title = getString(if (isCall) R.string.contact_call else R.string.contact_chat)
            if (actionsOfKind(isCall).isEmpty()) {
                view.text = title
                continue
            }
            val label = defaultAction(isCall)?.label
                ?: getString(if (isCall) R.string.contact_phone_call else R.string.contact_sms)
            val row = getString(R.string.contact_action_row, title, label)
            view.text = SpannableString(row).apply {
                setSpan(ForegroundColorSpan(labelColor), title.length, row.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    /** Long press on Call or Chat: pick which app a tap or swipe uses for this contact. */
    private fun showActionMenu(anchor: View, isCall: Boolean) {
        val lookupKey = contact?.lookupKey ?: return
        val actions = actionsOfKind(isCall)
        val current = defaultAction(isCall)
        // Hang the menu off the side the buttons sit on, so it opens into the screen
        val side = if (alignment == Gravity.END) Gravity.END else Gravity.START
        anchor.showPopupMenu(gravity = side, configure = { menu ->
            menu.add(Menu.NONE, 0, 0, if (isCall) R.string.contact_phone_call else R.string.contact_sms)
                .isChecked = current == null
            actions.forEachIndexed { index, action ->
                menu.add(Menu.NONE, index + 1, index + 1, action.label).isChecked = action == current
            }
            menu.setGroupCheckable(Menu.NONE, true, true)
        }) { item ->
            val mimeType = if (item.itemId == 0) "" else actions[item.itemId - 1].mimeType
            prefs.setContactDefault(lookupKey, isCall, mimeType)
            showDefaults()
        }
    }

    private fun startAction(intent: Intent) {
        try {
            startActivity(intent)
            close()
        } catch (e: Exception) {
            e.printStackTrace()
            requireContext().showToast(getString(R.string.contact_action_failed))
        }
    }

    private fun close() {
        findNavController().popBackStack(R.id.contactsFragment, true)
    }

    override fun onStart() {
        super.onStart()
        if (_binding?.contactPage?.isVisible == false) binding.search.showKeyboard(prefs.autoShowKeyboard)
    }

    override fun onStop() {
        binding.search.hideKeyboard()
        super.onStop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ---- List ----

    private sealed class ContactItem {
        data class Entry(val contact: Contact) : ContactItem()
        object Divider : ContactItem()
    }

    private inner class ContactsAdapter : RecyclerView.Adapter<ContactsAdapter.Holder>() {
        private var items: List<ContactItem> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(newItems: List<ContactItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(AdapterContactBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = with(holder.binding) {
            val gravity = alignment
            when (val item = items[position]) {
                is ContactItem.Divider -> {
                    contactTitle.isVisible = false
                    contactDivider.isVisible = true
                    (contactDivider.layoutParams as FrameLayout.LayoutParams).gravity = gravity or Gravity.CENTER_VERTICAL
                    root.setOnClickListener(null)
                    root.isClickable = false
                }
                is ContactItem.Entry -> {
                    contactDivider.isVisible = false
                    contactTitle.isVisible = true
                    contactTitle.text = item.contact.name
                    contactTitle.gravity = gravity
                    contactTitle.setOnClickListener { openContactPage(item.contact) }
                }
            }
        }

        inner class Holder(val binding: AdapterContactBinding) : RecyclerView.ViewHolder(binding.root)
    }
}
