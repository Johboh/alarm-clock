package dev.johboh.alarmclock

import android.content.Context

val Context.container: AppContainer
    get() = (applicationContext as AlarmClockApp).container

/** "UnknownHostException: example.com", for messages. */
fun Throwable.describe(): String = "${javaClass.simpleName}: ${message ?: "no message"}"
