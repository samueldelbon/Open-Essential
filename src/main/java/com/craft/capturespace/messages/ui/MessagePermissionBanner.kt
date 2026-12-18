package com.craft.capturespace.messages.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.craft.capturespace.messages.service.BriefNotificationListener
import com.craft.capturespace.ui.LocalTones
import com.craft.capturespace.ui.Pill

/** Notification listener component that captures messages. */
fun notificationListenerComponent(ctx: Context): ComponentName =
    ComponentName(ctx, BriefNotificationListener::class.java)

/**
 * Checks Settings.Secure "enabled_notification_listeners" for this app's listener component.
 * The system owns the setting, so no other permission is needed to read it.
 */
fun hasNotificationListenerAccess(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(
        ctx.contentResolver,
        "enabled_notification_listeners",
    ) ?: return false
    val me = notificationListenerComponent(ctx)
    return enabled.split(':').any { flat ->
        val cn = ComponentName.unflattenFromString(flat.trim()) ?: return@any false
        cn.packageName == me.packageName && cn.className == me.className
    }
}

fun openNotificationListenerSettings(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        Toast.makeText(ctx, "Este ajuste no está disponible en este teléfono.", Toast.LENGTH_SHORT).show()
    }
}

/**
 * Bento banner shown in the Messages inbox when Open Essential does not yet have notification
 * listener access. Tapping the button opens the system notification-listener settings page.
 */
@Composable
fun MessagePermissionBanner(
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
) {
    val t = LocalTones.current
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(hasNotificationListenerAccess(ctx)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = hasNotificationListenerAccess(ctx)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (enabled) return

    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(t.card)
            .border(1.dp, t.amber.copy(alpha = 0.6f), shape)
            .padding(16.dp)
    ) {
        Text(
            "ACCESO A NOTIFICACIONES",
            color = t.amber,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            letterSpacing = 1.4.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Activa el acceso para reunir aquí los mensajes de WhatsApp, Mensajes y Telegram y poder responderlos sin abrir cada app.",
            color = t.text2,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        Spacer(Modifier.height(12.dp))
        Pill(
            "Abrir ajustes de notificaciones",
            {
                openNotificationListenerSettings(ctx)
                onOpenSettings?.invoke()
            },
            Modifier.fillMaxWidth(),
            filled = true,
        )
    }
}
