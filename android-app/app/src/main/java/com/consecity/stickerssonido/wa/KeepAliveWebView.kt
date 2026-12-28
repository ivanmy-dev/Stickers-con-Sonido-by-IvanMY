package com.consecity.stickerssonido.wa

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.webkit.WebView

/**
 * WebView que mantiene visibilidad activa hacia Chromium mientras el usuario cambia
 * brevemente a la app de WhatsApp para ingresar el código de vinculación.
 */
class KeepAliveWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    @Volatile
    var keepVisibleInBackground: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            super.onWindowVisibilityChanged(if (value) View.VISIBLE else windowVisibility)
        }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(if (keepVisibleInBackground) View.VISIBLE else visibility)
    }
}
