package app.olauncher.helper.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.olauncher.data.Constants

object SearchHelper {

    /** Opens Google search with the search bar focused and the keyboard up. */
    fun openGoogleSearch(context: Context) {
        val intents = listOf(
            // Google app's search screen, opens with the keyboard showing
            Intent("android.search.action.GLOBAL_SEARCH").setPackage(Constants.GOOGLE_APP_PACKAGE),
            Intent().setClassName(Constants.GOOGLE_APP_PACKAGE, "com.google.android.googlequicksearchbox.SearchActivity"),
            // Any other search provider
            Intent("android.search.action.GLOBAL_SEARCH"),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/")),
        )
        for (intent in intents) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                return
            } catch (e: Exception) {
                // Try the next one
            }
        }
    }
}
