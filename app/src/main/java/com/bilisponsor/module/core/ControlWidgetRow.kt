package com.bilisponsor.module.core

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import tv.danmaku.biliplayerv2.widget.IControlWidget

/**
 * A `LinearLayout` the host player accepts as one of its own control widgets.
 *
 * Every container the player rebuilds (`actions_container_right`,
 * `top_end_widget_group`, the portrait title row) casts its children to
 * `tv.danmaku.biliplayerv2.widget.IControlWidget`. A plain `LinearLayout` in
 * there kills the player with a `ClassCastException`, which is why
 * BiliRoamingX ships `ControlWidgetLinearLayout` for exactly this purpose and
 * why the vote/create row could not simply be added to the bar.
 *
 * The interface is resolved at runtime from the host dex: the module's class
 * loader prefers host classes for `tv.danmaku.*`, so the interface implemented
 * here is the host's own (all of its members have default implementations).
 */
class ControlWidgetRow @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr), IControlWidget
