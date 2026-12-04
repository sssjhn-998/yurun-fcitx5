/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.content.Context
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add

class CandidateUi(override val ctx: Context, theme: Theme, private val horizontalView: View) : Ui {

    /** 语润 AI 常驻按钮：固定在候选栏最右侧，方便单手拇指顺手点击 */
    val yurunAiButton = ToolButton(ctx, R.drawable.ic_yurun_sparkle, theme).apply {
        id = View.generateViewId()
        contentDescription = "语润 AI"
    }

    val expandButton = ToolButton(ctx, R.drawable.ic_baseline_expand_more_24, theme).apply {
        id = R.id.expand_candidate_btn
        visibility = View.GONE
    }

    override val root = ctx.constraintLayout {
        add(yurunAiButton, lParams(dp(40), dp(40)) {
            centerVertically()
            endOfParent()
        })
        add(expandButton, lParams(dp(36), dp(40)) {
            centerVertically()
            before(yurunAiButton)
        })
        add(horizontalView, lParams {
            centerVertically()
            startOfParent()
            before(expandButton)
        })
    }
}
