package com.example.areaalert

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class LocationService : Service() {

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var locationManager: LocationManager? = null
    private var locationListener: LocationListener? = null
    
    private var alertsList = mutableListOf<LocationAlert>()
    private val PREFS_NAME = "AreaAlertPrefs"
    private val ALERTS_KEY = "saved_alerts"
    private val CHANNEL_ID = "LocationServiceChannel"
    private val ALERT_CHANNEL_ID = "AlertChannel"
    
    private var lastLocation: Location? = null
    private var currentRingtone: Ringtone? = null

    companion object {
        const val ACTION_ALERT_TRIGGERED = "com.example.areaalert.ALERT_TRIGGERED"
        const val ACTION_CHECK_ALERTS = "com.example.areaalert.CHECK_ALERTS"
        const val ACTION_STOP_ALARM = "com.example.areaalert.STOP_ALARM"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                lastLocation = locationResult.lastLocation
                loadAlerts()
                checkAllAlerts()
            }
        }

        locationListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                lastLocation = location
                loadAlerts()
                checkAllAlerts()
            }
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALARM) {
            stopAlarm()
            return START_STICKY
        }

        val notification = createForegroundNotification("Monitoring schedule and location...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(1, notification)
        }
        
        if (intent?.action == ACTION_CHECK_ALERTS) {
            loadAlerts()
            checkAllAlerts()
        } else {
            startLocationUpdates()
        }
        
        return START_STICKY
    }

    private fun stopAlarm() {
        currentRingtone?.let {
            if (it.isPlaying) {
                it.stop()
                Toast.makeText(this, "Alarm stopped", Toast.LENGTH_SHORT).show()
            }
        }
        currentRingtone = null
        
        // Also cancel the alert notification
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancelAll() // Or use specific ID if needed, but cancelAll is simpler for "Stop"
    }

    private fun startLocationUpdates() {
        val googleApiAvailability = GoogleApiAvailability.getInstance()
        val resultCode = googleApiAvailability.isGooglePlayServicesAvailable(this)

        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            fusedLocationClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) lastLocation = loc
            }

            if (resultCode == ConnectionResult.SUCCESS) {
                val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 10000)
                    .setMinUpdateIntervalMillis(5000)
                    .build()
                
                fusedLocationClient.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
                    .addOnFailureListener {
                        startLocationManagerUpdates()
                    }
            } else {
                startLocationManagerUpdates()
            }
        }
    }

    private fun startLocationManagerUpdates() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                if (locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                    locationManager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 5000L, 0f, locationListener!!)
                }
                if (locationManager?.isProviderEnabled(LocationManager.NETWORK_PROVIDER) == true) {
                    locationManager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, locationListener!!)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun checkAllAlerts() {
        val currentTime = System.currentTimeMillis()
        var listChanged = false

        for (alert in alertsList) {
            if (alert.isTriggered) continue

            // If the time is reached, trigger the alert
            if (currentTime >= alert.targetTimeInMillis) {
                alert.isTriggered = true
                listChanged = true
                
                var distance = -1f
                var isArrived = false
                
                lastLocation?.let {
                    val targetLoc = Location("").apply {
                        latitude = alert.lat
                        longitude = alert.lng
                    }
                    distance = it.distanceTo(targetLoc)
                    isArrived = distance < 100
                }

                triggerAlert(alert, isArrived, distance)
            }
        }
        
        if (listChanged) {
            saveAlerts()
            sendBroadcast(Intent(ACTION_ALERT_TRIGGERED))
        }
    }

    private fun triggerAlert(alert: LocationAlert, isArrived: Boolean, distance: Float) {
        val title = if (isArrived) "Destination Reached!" else "Alert: Time Reached!"
        val message = if (distance < 0) {
            "Scheduled time for '${alert.name}' reached (Location unknown)."
        } else if (isArrived) {
            "You arrived at '${alert.name}' on schedule."
        } else {
            "Scheduled time for '${alert.name}' reached, but you are ${distance.toInt()}m away."
        }

        val soundUri = if (alert.ringtoneUri != null) Uri.parse(alert.ringtoneUri) else RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

        try {
            stopAlarm() // Stop any previous ringtone
            val r = RingtoneManager.getRingtone(applicationContext, soundUri)
            val aa = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            r.audioAttributes = aa
            r.play()
            currentRingtone = r
        } catch (e: Exception) {}

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        // Add a "Stop" button to the notification
        val stopIntent = Intent(this, LocationService::class.java).apply {
            action = ACTION_STOP_ALARM
        }
        val stopPendingIntent = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setSound(null) // Sound played manually via Ringtone object for better control
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setFullScreenIntent(pendingIntent, true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Sound", stopPendingIntent)
            .build()

        notificationManager.notify(alert.hashCode(), notification)

        android.os.Handler(Looper.getMainLooper()).post {
            Toast.makeText(this, "$title: $message", Toast.LENGTH_LONG).show()
        }

        val broadcastIntent = Intent(ACTION_ALERT_TRIGGERED).apply {
            putExtra("title", title)
            putExtra("message", message)
        }
        sendBroadcast(broadcastIntent)
    }

    private fun loadAlerts() {
        val sharedPreferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = sharedPreferences.getString(ALERTS_KEY, null)
        if (json != null) {
            val type = object : TypeToken<MutableList<LocationAlert>>() {}.type
            alertsList = Gson().fromJson(json, type)
        }
    }

    private fun saveAlerts() {
        val sharedPreferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = Gson().toJson(alertsList)
        sharedPreferences.edit().putString(ALERTS_KEY, json).apply()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)

            val serviceChannel = NotificationChannel(
                CHANNEL_ID, "Location Monitoring", NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(serviceChannel)

            val alertChannel = NotificationChannel(
                ALERT_CHANNEL_ID, "Location Alerts", NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableLights(true)
                enableVibration(true)
                setSound(null, null) // Make channel silent to use manual ringtone playback
            }
            manager.createNotificationChannel(alertChannel)
        }
    }

    private fun createForegroundNotification(content: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AreaAlert Active")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        stopAlarm()
        fusedLocationClient.removeLocationUpdates(locationCallback)
        locationListener?.let { locationManager?.removeUpdates(it) }
    }
}