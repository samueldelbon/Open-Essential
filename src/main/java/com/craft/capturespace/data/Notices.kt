package com.craft.capturespace.data

import kotlinx.coroutines.flow.MutableSharedFlow

/** Short in-app Bento banners ("Recordatorio creado", "Evento creado"). */
object Notices {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages

    fun show(text: String) {
        _messages.tryEmit(text)
    }
}
