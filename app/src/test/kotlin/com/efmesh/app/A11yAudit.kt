// SPDX-License-Identifier: GPL-3.0-or-later
package com.efmesh.app

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import app.cash.paparazzi.RenderExtension
import app.cash.paparazzi.Snapshot
import app.cash.paparazzi.SnapshotHandler

/**
 * Accessibility checks on the real Compose semantics tree of every rendered screen (what TalkBack reads), run
 * inside Paparazzi on the JVM: no emulator, no Robolectric. [Collector] is a render extension that wraps the
 * screen in a plain FrameLayout (same size, nothing drawn) and reads the semantics after each draw.
 */
object A11yAudit {
    /** One node as TalkBack would get it (merged tree), plus unmerged text layout facts. */
    data class Node(
        val label: String, val role: Role?, val heading: Boolean, val live: Boolean, val actionable: Boolean,
        val hidden: Boolean, val disabled: Boolean, val widthDp: Float, val heightDp: Float, val state: String?,
        val contentDescription: List<String>?,
    )

    data class Report(val merged: List<Node>, val clippedTexts: List<String>) {
        val headings get() = merged.filter { it.heading }
        val live get() = merged.filter { it.live }
        fun find(text: String) = merged.filter { text in it.label }
    }

    /** Collects the semantics of whatever was drawn last. */
    class Collector : RenderExtension {
        var last: Report? = null
        override fun renderView(contentView: View): View = object : FrameLayout(contentView.context) {
            init { addView(contentView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
            override fun dispatchDraw(canvas: Canvas) {
                super.dispatchDraw(canvas)
                val root = findRoot(this) ?: return
                last = report(root, context)
            }
        }
    }

    /**
     * No images written: for tests that only look at semantics. The frame handler is a proxy because its
     * handle(BufferedImage) can't be named here (java.awt isn't on the Android unit-test compile classpath).
     */
    object NoImages : SnapshotHandler {
        override fun newFrameHandler(snapshot: Snapshot, frameCount: Int, fps: Int): SnapshotHandler.FrameHandler =
            java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SnapshotHandler.FrameHandler::class.java)) { _, _, _ -> null }
                as SnapshotHandler.FrameHandler
        override fun close() = Unit
    }

    private fun findRoot(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findRoot(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun <T> SemanticsConfiguration.has(key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>) = getOrNull(key) != null

    fun report(root: ViewRootForTest, ctx: Context): Report {
        val d = ctx.resources.displayMetrics.density
        val owner = root.semanticsOwner
        val merged = owner.getAllSemanticsNodes(mergingEnabled = true).filter { !it.isRoot }.map { n -> node(n, d) }
        val clipped = owner.getAllSemanticsNodes(mergingEnabled = false).mapNotNull { n -> clippedText(n) }
        return Report(merged, clipped)
    }

    private fun node(n: SemanticsNode, density: Float): Node {
        val c = n.config
        val desc = c.getOrNull(SemanticsProperties.ContentDescription)
        val text = c.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()
        val edit = c.getOrNull(SemanticsProperties.EditableText)?.text
        // What TalkBack reads: the content description when there is one (it replaces the text), else the text.
        val label = (desc?.takeIf { d -> d.any { it.isNotBlank() } } ?: (text + listOfNotNull(edit))).filter { it.isNotBlank() }.joinToString(" | ")
        @Suppress("DEPRECATION")
        val hidden = c.has(SemanticsProperties.HideFromAccessibility) || c.has(SemanticsProperties.InvisibleToUser)
        return Node(
            label = label, role = c.getOrNull(SemanticsProperties.Role), heading = c.has(SemanticsProperties.Heading),
            live = c.getOrNull(SemanticsProperties.LiveRegion).let { it == LiveRegionMode.Polite || it == LiveRegionMode.Assertive },
            actionable = c.has(SemanticsActions.OnClick) || c.has(SemanticsActions.SetText),
            hidden = hidden, disabled = c.has(SemanticsProperties.Disabled),
            widthDp = n.size.width / density, heightDp = n.size.height / density,
            state = c.getOrNull(SemanticsProperties.StateDescription), contentDescription = desc,
        )
    }

    /** A Text whose words don't fit and are cut off (not ellipsised on purpose): the large-text failure. */
    private fun clippedText(n: SemanticsNode): String? {
        val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val out = mutableListOf<TextLayoutResult>()
        if (get(out) != true) return null
        val r = out.firstOrNull() ?: return null
        if (r.layoutInput.overflow == TextOverflow.Ellipsis) return null
        // Not hasVisualOverflow: under layoutlib the paragraph width is the constraint, so it flags every short line.
        // Cut off = a line runs past the box, or lines were dropped (max lines / height).
        val wide = (0 until r.lineCount).any { r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1f }
        if (!wide && !r.didOverflowHeight && !r.multiParagraph.didExceedMaxLines) return null
        // Text fields scroll their own text; only plain Text counts.
        if (n.config.has(SemanticsActions.SetText)) return null
        return r.layoutInput.text.text.take(60)
    }

    /** Minimum touch target (Material, Android accessibility guidance; PRODUCT rule 2). */
    const val MIN_TARGET_DP = 48f

    /**
     * Known, documented exceptions to the 48 dp rule (docs/A11Y-ANDROID.md): "More below", a shortcut for a swipe,
     * hidden from TalkBack (which scrolls by itself).
     */
    private fun exempt(n: Node) = n.hidden

    /** Everything that must hold on every screen. Empty list = pass. */
    fun problems(r: Report, needsHeading: Boolean = true): List<String> {
        val out = mutableListOf<String>()
        for (n in r.merged) {
            if (n.contentDescription?.any { it.isBlank() } == true) out += "empty contentDescription (${n.role})"
            if (!n.actionable || exempt(n)) continue
            if (n.label.isBlank()) out += "control with no label (${n.role}, ${n.widthDp.toInt()}x${n.heightDp.toInt()} dp)"
            // 0.5 dp slack: dp -> px rounding.
            if (n.widthDp + 0.5f < MIN_TARGET_DP || n.heightDp + 0.5f < MIN_TARGET_DP)
                out += "touch target ${"%.0f".format(n.widthDp)}x${"%.0f".format(n.heightDp)} dp < 48: '${n.label.take(40)}'"
        }
        if (needsHeading && r.headings.isEmpty()) out += "no heading on the screen"
        for (t in r.clippedTexts) out += "text cut off: '$t'"
        return out
    }
}
