package eu.streamx.app

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/**
 * Fenêtre de message des lecteurs (flux en erreur), au style de l'appli : panneau gris foncé et boutons en pilule,
 * gris au repos et blancs sous la télécommande. Le premier choix a le focus à l'ouverture.
 */
fun showPlayerDialog(act: Activity, message: String, choices: List<Pair<String, () -> Unit>>, onCancel: (() -> Unit)? = null): Dialog {
    val d = act.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(40).toFloat() }
    val font = runCatching { ResourcesCompat.getFont(act, R.font.figtree) }.getOrNull()
    val dialog = Dialog(act)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val panel = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(24), dp(24), dp(24), dp(20))
        background = GradientDrawable().apply { setColor(0xFF1C1D21.toInt()); cornerRadius = dp(22).toFloat() }
    }
    panel.addView(TextView(act).apply {
        text = message
        setTextColor(Color.WHITE)
        textSize = 17f
        typeface = font
        gravity = Gravity.CENTER
    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(18) })
    val buttons = choices.map { (label, action) ->
        TextView(act).apply {
            text = label
            textSize = 15f
            typeface = font
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPadding(dp(20), dp(10), dp(20), dp(10))
            isFocusable = true
            isClickable = true
            setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(0xFF0B0D19.toInt(), Color.WHITE)))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), pill(0xFFF4F5FA.toInt()))
                addState(intArrayOf(android.R.attr.state_pressed), pill(0x42FFFFFF))
                addState(intArrayOf(), pill(0x24FFFFFF))
            }
            setOnClickListener { dialog.dismiss(); action() }
        }
    }
    buttons.forEach { b ->
        panel.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
    }
    dialog.setContentView(panel)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    if (onCancel != null) dialog.setOnCancelListener { onCancel() }
    dialog.show()
    val screen = act.resources.displayMetrics.widthPixels
    dialog.window?.setLayout(minOf(dp(400), (screen * 0.9f).toInt()), ViewGroup.LayoutParams.WRAP_CONTENT)
    buttons.firstOrNull()?.requestFocus()
    return dialog
}
