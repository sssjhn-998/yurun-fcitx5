/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.popup

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.ViewOutlineProvider
import android.widget.TextView
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.gravityCenter

class PopupEntryUi(override val ctx: Context, private val theme: Theme, keyHeight: Int, private val radius: Float) : Ui {

    var lastShowTime = -1L

    val textView = view(::AutoScaleTextView) {
        textSize = 23f
        gravity = gravityCenter
        setTextColor(theme.popupTextColor)
    }

    private val bgDrawable = GradientDrawable().apply {
        cornerRadius = radius
        setColor(theme.popupBackgroundColor)
    }

    override val root = constraintLayout {
        background = bgDrawable
        outlineProvider = ViewOutlineProvider.BACKGROUND
        elevation = dp(2f)
        add(textView, lParams(matchParent, keyHeight) {
            topOfParent()
            centerHorizontally()
        })
    }

    fun setText(text: String) {
        if (text.contains("松手清空")) {
            bgDrawable.setColor(android.graphics.Color.parseColor("#FF3B30"))
            textView.setTextColor(android.graphics.Color.WHITE)
            textView.textSize = 15f
        } else if (text.length >= 3) {
            bgDrawable.setColor(theme.popupBackgroundColor)
            textView.setTextColor(theme.popupTextColor)
            textView.textSize = 13.5f
        } else {
            bgDrawable.setColor(theme.popupBackgroundColor)
            textView.setTextColor(theme.popupTextColor)
            textView.textSize = 23f
        }
        textView.text = text
    }
}
