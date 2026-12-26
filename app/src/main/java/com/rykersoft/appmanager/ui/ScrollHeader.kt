package com.rykersoft.appmanager.ui

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt

/** Shrinking the header already moves the rows, so spend that distance only once. */
internal class ScrollHeader(private val scroll: ScrollableState) : NestedScrollConnection {
    private var height = 0f
    private var hidden by mutableFloatStateOf(0f)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y == 0f || (available.y < 0f && hidden == 0f && !scroll.canScrollForward)) return Offset.Zero
        val before = hidden
        hidden = (hidden - available.y).coerceIn(0f, height)
        return Offset(0f, before - hidden)
    }

    fun modifier(): Modifier = Modifier.clipToBounds().layout { measurable, constraints ->
        val header = measurable.measure(constraints)
        val fullyHidden = height > 0f && hidden == height
        height = header.height.toFloat()
        hidden = if (fullyHidden) height else hidden.coerceAtMost(height)
        val offset = hidden.roundToInt()
        layout(header.width, header.height - offset) { header.placeRelative(0, -offset) }
    }
}
