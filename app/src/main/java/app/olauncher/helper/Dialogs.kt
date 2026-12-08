package app.olauncher.helper

import android.content.Context
import android.graphics.Rect
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.CheckedTextView
import android.widget.FrameLayout
import androidx.annotation.MenuRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.ListPopupWindow
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import app.olauncher.R
import app.olauncher.data.Prefs
import app.olauncher.databinding.DialogBaseBinding

/**
 * Shows a popup menu hanging off the end edge of this view, or the start edge with
 * [gravity] Gravity.START for views near the start of the screen.
 * [configure] can add or tweak items before the menu is shown.
 *
 * The launcher window uses FLAG_LAYOUT_NO_LIMITS, so a stock PopupMenu thinks the whole
 * display is free and drops under the navigation buttons. This places the list itself:
 * below the view if it fits above the buttons, else above it, else scrolling in the larger gap.
 */
fun View.showPopupMenu(
    @MenuRes menuRes: Int = 0,
    gravity: Int = Gravity.END,
    configure: (Menu) -> Unit = {},
    onItemClick: (MenuItem) -> Unit,
): ListPopupWindow {
    // A PopupMenu only to build the Menu, so menu resources and configure work as before
    val menu = PopupMenu(context, this).menu
    if (menuRes != 0) MenuInflater(context).inflate(menuRes, menu)
    configure(menu)
    val items = (0 until menu.size()).map { menu.getItem(it) }.filter { it.isVisible }

    val popup = ListPopupWindow(context, null, androidx.appcompat.R.attr.popupMenuStyle)
    val adapter = PopupItemsAdapter(items)
    popup.setAdapter(adapter)
    popup.anchorView = this
    popup.setDropDownGravity(gravity)
    popup.isModal = true
    popup.setOnItemClickListener { _, _, position, _ ->
        val item = items[position]
        if (item.isEnabled) {
            onItemClick(item)
            popup.dismiss()
        }
    }

    // Measure the list, then fit it between the system bars
    val parent = FrameLayout(context)
    var width = 0
    var height = 0
    for (i in items.indices) {
        val view = adapter.getView(i, null, parent)
        view.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        width = maxOf(width, view.measuredWidth)
        height += view.measuredHeight
    }
    val padding = Rect().also { popup.background?.getPadding(it) }
    height += padding.top + padding.bottom
    popup.setContentWidth(maxOf(width, 112.dpToPx()))

    val insets = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.systemBars())
    val location = IntArray(2).also { getLocationOnScreen(it) }
    val screenHeight = rootView.height
    val margin = 8.dpToPx()
    val spaceBelow = screenHeight - (insets?.bottom ?: 0) - (location[1] + this.height) - margin
    val spaceAbove = location[1] - (insets?.top ?: 0) - margin
    when {
        height <= spaceBelow -> Unit
        height <= spaceAbove -> popup.verticalOffset = -(this.height + height)
        spaceBelow >= spaceAbove -> popup.height = spaceBelow
        else -> {
            popup.height = spaceAbove
            popup.verticalOffset = -(this.height + spaceAbove)
        }
    }
    popup.show()
    return popup
}

/** Menu rows like a PopupMenu's: the app's menu text, a radio mark on checkable items. */
private class PopupItemsAdapter(private val items: List<MenuItem>) : BaseAdapter() {
    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = items[position].itemId.toLong()
    override fun isEnabled(position: Int) = items[position].isEnabled

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val context = parent.context
        val view = convertView as? CheckedTextView ?: CheckedTextView(context).apply {
            TextViewCompat.setTextAppearance(this, R.style.OlPopupMenuText)
            minHeight = 48.dpToPx()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16.dpToPx(), 0, 16.dpToPx(), 0)
            compoundDrawablePadding = 16.dpToPx()
        }
        val item = items[position]
        view.text = item.title
        view.alpha = if (item.isEnabled) 1f else 0.5f
        if (item.isCheckable) {
            val indicator = TypedValue()
            context.theme.resolveAttribute(android.R.attr.listChoiceIndicatorSingle, indicator, true)
            view.setCheckMarkDrawable(indicator.resourceId)
            view.isChecked = item.isChecked
        } else {
            view.checkMarkDrawable = null
        }
        return view
    }
}

/**
 * App dialog: shows without bringing back a hidden status bar, and blurs the
 * screen behind it on Android 12+, fading blur and dialog out together on dismiss.
 */
class OlDialog(context: Context) : AlertDialog(context) {

    private var blur: WindowBlur? = null

    fun showRespectingStatusBar() {
        val window = window
        if (window == null || Prefs(context).showStatusBar) {
            show()
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            show()
            window.hideStatusBar()
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        blur = window?.let { WindowBlur(it).apply { fadeIn() } }
    }

    override fun dismiss() {
        val blur = blur ?: return super.dismiss()
        this.blur = null
        blur.fadeOut { super.dismiss() }
    }
}

/**
 * Builds a dialog using the app's own layout: a title row with a close icon,
 * an optional [message] or custom [content], and a text [action] at the end
 * (pass 0 for no action, closing only with the close icon).
 * [content] receives the container so the inflated view keeps its XML margins.
 */
fun Context.createDialog(
    @StringRes title: Int,
    @StringRes action: Int,
    @StringRes message: Int = 0,
    @StringRes neutral: Int = 0,
    onNeutral: () -> Unit = {},
    onAction: () -> Unit = {},
    content: ((ViewGroup) -> View)? = null,
): OlDialog {
    val dialog = OlDialog(this)
    val binding = DialogBaseBinding.inflate(LayoutInflater.from(dialog.context))
    binding.tvTitle.setText(title)
    if (action != 0) binding.tvAction.setText(action)
    else binding.tvAction.isVisible = false
    if (message != 0) {
        binding.tvMessage.setText(message)
        binding.tvMessage.isVisible = true
    }
    if (neutral != 0) {
        binding.tvNeutral.setText(neutral)
        binding.tvNeutral.isVisible = true
    }
    content?.let {
        binding.contentContainer.addView(it(binding.contentContainer))
        binding.contentContainer.isVisible = true
    }
    dialog.setView(binding.root)
    binding.ivClose.setOnClickListener { dialog.dismiss() }
    binding.tvNeutral.setOnClickListener {
        onNeutral()
        dialog.dismiss()
    }
    binding.tvAction.setOnClickListener {
        onAction()
        dialog.dismiss()
    }
    return dialog
}

/** Title with a close icon, a message and a single action. */
fun Context.showMessageDialog(
    @StringRes title: Int,
    @StringRes message: Int,
    @StringRes action: Int,
    onAction: () -> Unit,
): OlDialog {
    val dialog = createDialog(title, action, message = message, onAction = onAction)
    dialog.showRespectingStatusBar()
    return dialog
}
