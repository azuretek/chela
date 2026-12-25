package com.azuretek.claw.android

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The screen a device that is waiting for approval shows, the Android half of the
 * iPhone's PairingView.
 *
 * Every word on it is the spec's (core/spec/pairing.json, copy), and the command and the
 * requirement come from [PairingState], so the three clients say the same thing: what
 * to run on the gateway host, that this device cannot approve itself, and that the
 * screen clears on its own once the request is approved.
 *
 * A revoked session would rather land on the Settings surface's gateway row
 * (Pairing.route); until this client hosts Settings, both entries draw this screen.
 */
class PairingScreen(context: Context, private val pairing: Pairing) {
    companion object {
        const val TAG = "pairing-screen"
        const val COMMAND_TAG = "pairing-command"
    }

    private fun text(context: Context, size: Float, bold: Boolean = false, mono: Boolean = false) = TextView(context).apply {
        textSize = size
        setTextColor(Color.BLACK)
        setPadding(0, 12, 0, 12)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (mono) typeface = Typeface.MONOSPACE
    }

    private val requirement = text(context, 16f)
    private val command = text(context, 16f, mono = true).apply {
        tag = COMMAND_TAG
        setTextIsSelectable(true)
    }
    private val requestIdRow = text(context, 14f)
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(48, 96, 48, 48)
        addView(text(context, 24f, bold = true).apply { text = pairing.copy["title"] })
        addView(text(context, 16f).apply { text = pairing.copy["body"] })
        addView(requirement)
        addView(text(context, 14f, bold = true).apply { text = pairing.copy["commandLabel"] })
        addView(command)
        addView(text(context, 14f).apply { text = pairing.copy["cannotRunHere"] })
        addView(requestIdRow)
        addView(text(context, 14f).apply { text = pairing.copy["deviceIdLabel"] + ": " + (Build.MANUFACTURER + " " + Build.MODEL).trim() })
        addView(text(context, 14f).apply { text = pairing.copy["waiting"] })
    }

    val view: ScrollView = ScrollView(context).apply {
        tag = TAG
        contentDescription = TAG
        setBackgroundColor(Color.WHITE)
        addView(column)
        visibility = View.GONE
    }

    /** Draw the state: up while pairing, with the current refusal's command and requirement. */
    fun render(state: PairingState) {
        if (!state.isPairing) {
            view.visibility = View.GONE
            return
        }
        requirement.text = state.requirement
        command.text = state.approveCommand
        val id = state.refusal?.requestId
        requestIdRow.visibility = if (id == null) View.GONE else View.VISIBLE
        requestIdRow.text = pairing.copy["requestIdLabel"] + ": " + (id ?: "")
        view.visibility = View.VISIBLE
    }

    /** The command on screen now, for a test that reads it. */
    val shownCommand: String get() = command.text.toString()
}
