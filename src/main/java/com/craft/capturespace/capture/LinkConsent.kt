package com.craft.capturespace.capture

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.craft.capturespace.App
import com.craft.capturespace.ui.ThemeStore
import com.craft.capturespace.ui.isDarkAppTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Asked once, on the first shared link: may the app read that link's public page?
 * The answer is saved as the "Fetch previews for links I share" setting and can be changed there.
 */
object LinkConsent {
    const val TITLE = "¿Obtener vistas previas de enlaces?"
    const val MESSAGE = "Para describir los enlaces que compartes, Open Essential puede leer la página pública de ese enlace: su título, " +
        "descripción e imagen de vista previa. Solo se solicita la dirección del enlace; tus capturas y notas nunca se envían. " +
        "No se leen las publicaciones que requieren iniciar sesión ni las privadas.\n\n" +
        "Puedes cambiar esto en cualquier momento en Ajustes > Enlaces."

    const val FETCH = "OBTENER VISTAS PREVIAS"
    const val NOT_NOW = "AHORA NO"

    fun show(a: Activity, onAnswer: (Boolean) -> Unit) {
        var answered = false
        val answer = { fetch: Boolean ->
            if (!answered) {
                answered = true
                App.instance.settings.linkPreviews = if (fetch) "on" else "off"
                onAnswer(fetch)
            }
        }
        val systemDark = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val dark = isDarkAppTheme(ThemeStore.theme.value, systemDark)
        val surface = if (dark) Color.BLACK else Color.parseColor("#F5F5F5")
        val border = if (dark) Color.parseColor("#262626") else Color.parseColor("#E0E0E0")
        val textColor = if (dark) Color.WHITE else Color.parseColor("#111111")
        val text2 = if (dark) Color.parseColor("#CFCFCF") else Color.parseColor("#3D3D3D")
        val amber = if (dark) Color.parseColor("#F5C400") else Color.parseColor("#D99B00")
        fun dp(v: Int): Int = (v * a.resources.displayMetrics.density + 0.5f).toInt()

        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(22), dp(22), dp(18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(surface)
                setStroke(max(1, dp(1)), border)
            }
        }

        val title = TextView(a).apply {
            text = TITLE.uppercase(Locale.forLanguageTag("es"))
            setTextColor(textColor)
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            letterSpacing = 0.06f
            setLineSpacing(0f, 1.15f)
        }
        card.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val body = TextView(a).apply {
            text = MESSAGE
            setTextColor(text2)
            textSize = 13f
            setLineSpacing(0f, 1.2f)
            setPadding(0, dp(12), 0, dp(18))
        }
        card.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val buttons = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        fun button(label: String, bg: Int?, stroke: Int?, fg: Int, onClick: () -> Unit): TextView {
            val fill = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(50).toFloat()
                if (bg != null) setColor(bg) else setColor(Color.TRANSPARENT)
                if (stroke != null) setStroke(max(1, dp(1)), stroke)
            }
            val ripple = if (bg != null) Color.argb(50, 0, 0, 0) else Color.argb(45, Color.red(amber), Color.green(amber), Color.blue(amber))
            return TextView(a).apply {
                text = label
                setTextColor(fg)
                textSize = 10.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                letterSpacing = 0.08f
                gravity = Gravity.CENTER
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = RippleDrawable(ColorStateList.valueOf(ripple), fill, null)
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }
        }

        val negative = button(NOT_NOW, null, border, text2) {
            answer(false)
            dialog.dismiss()
        }
        buttons.addView(negative, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8)
        })
        val positive = button(FETCH, amber, null, Color.BLACK) {
            answer(true)
            dialog.dismiss()
        }
        buttons.addView(positive, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val container = FrameLayout(a).apply {
            setPadding(dp(20), dp(20), dp(20), dp(20))
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(container)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(min(a.resources.displayMetrics.widthPixels, dp(460)), WindowManager.LayoutParams.WRAP_CONTENT)
        }
        // Dismissed without a choice: nothing is fetched and the question comes back next time.
        dialog.setOnCancelListener {
            if (!answered) {
                answered = true
                App.instance.settings.linkPreviews = "ask"
                onAnswer(false)
            }
        }
        dialog.show()
    }
}
