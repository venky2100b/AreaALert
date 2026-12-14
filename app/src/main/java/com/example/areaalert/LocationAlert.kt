package com.example.areaalert

data class LocationAlert(
    val name: String,
    val lat: Double,
    val lng: Double,
    val targetTimeInMillis: Long,
    var isTriggered: Boolean = false,
    val ringtoneUri: String? = null
)