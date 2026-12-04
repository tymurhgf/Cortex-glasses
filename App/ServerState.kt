package com.cortex.glasses

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

object ServerState {
    data class Event(val time: Long, val text: String)

    val running = MutableStateFlow(false)
    val serverError = MutableStateFlow<String?>(null)
    val lastSeen = MutableStateFlow(0L)
    val glassesIp = MutableStateFlow("")
    val ttsUkrainian = MutableStateFlow(true)
    val events = MutableStateFlow<List<Event>>(emptyList())

    fun glassesSeen(ip: String) {
        if (ip == "127.0.0.1" || ip == "::1") return
        lastSeen.value = System.currentTimeMillis()
        glassesIp.value = ip
    }

    fun log(text: String) {
        events.update { (listOf(Event(System.currentTimeMillis(), text)) + it).take(60) }
    }
}
