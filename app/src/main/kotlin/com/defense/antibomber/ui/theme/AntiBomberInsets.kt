package com.defense.antibomber.ui.theme

import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

fun enableAntiBomberEdgeToEdge(activity: ComponentActivity) {
    activity.enableEdgeToEdge()
}

object AntiBomberInsets {
    private val SYSTEM_BARS_AND_CUTOUT: Int =
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

    private val SYSTEM_BARS_CUTOUT_AND_IME: Int =
        SYSTEM_BARS_AND_CUTOUT or WindowInsetsCompat.Type.ime()

    fun enableEdgeToEdge(activity: ComponentActivity) {
        enableAntiBomberEdgeToEdge(activity)
    }

    fun applySystemBarPadding(
        view: View,
        applyLeft: Boolean = true,
        applyTop: Boolean = true,
        applyRight: Boolean = true,
        applyBottom: Boolean = true,
        includeIme: Boolean = true,
    ) {
        val initialLeft = view.paddingLeft
        val initialTop = view.paddingTop
        val initialRight = view.paddingRight
        val initialBottom = view.paddingBottom
        val typeMask = if (includeIme) SYSTEM_BARS_CUTOUT_AND_IME else SYSTEM_BARS_AND_CUTOUT

        ViewCompat.setOnApplyWindowInsetsListener(view) { target, windowInsets ->
            val insets = windowInsets.getInsets(typeMask)
            target.setPadding(
                initialLeft + if (applyLeft) insets.left else 0,
                initialTop + if (applyTop) insets.top else 0,
                initialRight + if (applyRight) insets.right else 0,
                initialBottom + if (applyBottom) insets.bottom else 0,
            )
            windowInsets
        }
        requestApplyInsetsWhenAttached(view)
    }

    fun applyTopBarInsets(view: View) {
        applySystemBarPadding(
            view = view,
            applyLeft = true,
            applyTop = true,
            applyRight = true,
            applyBottom = false,
            includeIme = false,
        )
    }

    fun applyBottomContentInsets(view: View, includeIme: Boolean = true) {
        applySystemBarPadding(
            view = view,
            applyLeft = true,
            applyTop = false,
            applyRight = true,
            applyBottom = true,
            includeIme = includeIme,
        )
    }

    fun applyAllInsets(view: View, includeIme: Boolean = true) {
        applySystemBarPadding(
            view = view,
            applyLeft = true,
            applyTop = true,
            applyRight = true,
            applyBottom = true,
            includeIme = includeIme,
        )
    }

    private fun requestApplyInsetsWhenAttached(view: View) {
        if (view.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(view)
            return
        }
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(attachedView: View) {
                    attachedView.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(attachedView)
                }

                override fun onViewDetachedFromWindow(detachedView: View) = Unit
            },
        )
    }
}
