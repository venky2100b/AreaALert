package com.example.areaalert

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.*
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.location.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var alertsList = mutableListOf<LocationAlert>()
    private var selectedTimeCalendar = Calendar.getInstance()
    private var selectedRingtoneUri: Uri? = null
    private val PREFS_NAME = "AreaAlertPrefs"
    private val ALERTS_KEY = "saved_alerts"
    private var editingIndex = -1

    private val ringtonePickerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val uri = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            if (uri != null) {
                selectedRingtoneUri = uri
                val ringtoneButton = findViewById<Button>(R.id.ringtone_button)
                val ringtoneName = RingtoneManager.getRingtone(this, uri).getTitle(this)
                ringtoneButton.text = "Ringtone: $ringtoneName"
            }
        }
    }

    private val alertReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val title = intent?.getStringExtra("title")
            val message = intent?.getStringExtra("message")
            
            loadAlerts()
            updateAlertsDisplay()

            if (title != null && message != null) {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton("OK") { _, _ ->
                        stopAlarm()
                    }
                    .show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)

        val nameInput = findViewById<EditText>(R.id.name_input)
        val latInput = findViewById<EditText>(R.id.lat_input)
        val lngInput = findViewById<EditText>(R.id.lng_input)
        val timeButton = findViewById<Button>(R.id.time_button)
        val ringtoneButton = findViewById<Button>(R.id.ringtone_button)
        val useCurrentLocationButton = findViewById<Button>(R.id.use_current_location_button)
        val addAlertButton = findViewById<Button>(R.id.add_alert_button)
        val clearAllButton = findViewById<Button>(R.id.clear_all_button)

        loadAlerts()
        updateAlertsDisplay()
        requestPermissions()

        clearAllButton.setOnClickListener {
            if (alertsList.isNotEmpty()) {
                alertsList.forEach { cancelAlarm(it) }
                alertsList.clear()
                editingIndex = -1
                addAlertButton.text = "Add Location Alert"
                saveAlerts()
                updateAlertsDisplay()
                Toast.makeText(this, "All alerts cleared", Toast.LENGTH_SHORT).show()
            }
        }

        useCurrentLocationButton.setOnClickListener {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                fusedLocationClient.lastLocation.addOnSuccessListener { location ->
                    if (location != null) {
                        latInput.setText(location.latitude.toString())
                        lngInput.setText(location.longitude.toString())
                    }
                }
            } else {
                requestPermissions()
            }
        }

        timeButton.setOnClickListener {
            val now = Calendar.getInstance()
            TimePickerDialog(this, { _, hour, minute ->
                selectedTimeCalendar.set(Calendar.HOUR_OF_DAY, hour)
                selectedTimeCalendar.set(Calendar.MINUTE, minute)
                selectedTimeCalendar.set(Calendar.SECOND, 0)
                selectedTimeCalendar.set(Calendar.MILLISECOND, 0)
                
                if (selectedTimeCalendar.before(Calendar.getInstance())) {
                    selectedTimeCalendar.add(Calendar.DATE, 1)
                }
                
                val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
                timeButton.text = "Time Set: ${timeFormat.format(selectedTimeCalendar.time)}"
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), true).show()
        }

        ringtoneButton.setOnClickListener {
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Select Alert Ringtone")
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, selectedRingtoneUri)
            }
            ringtonePickerLauncher.launch(intent)
        }

        addAlertButton.setOnClickListener {
            val name = nameInput.text.toString()
            val lat = latInput.text.toString().toDoubleOrNull()
            val lng = lngInput.text.toString().toDoubleOrNull()

            if (name.isNotEmpty() && lat != null && lng != null) {
                val newAlert = LocationAlert(
                    name, lat, lng, 
                    selectedTimeCalendar.timeInMillis, 
                    false, 
                    selectedRingtoneUri?.toString()
                )
                
                if (editingIndex != -1) {
                    cancelAlarm(alertsList[editingIndex])
                    alertsList[editingIndex] = newAlert
                    editingIndex = -1
                    addAlertButton.text = "Add Location Alert"
                } else {
                    alertsList.add(newAlert)
                }
                
                scheduleAlarm(newAlert)
                saveAlerts()
                updateAlertsDisplay()
                
                nameInput.text.clear()
                latInput.text.clear()
                lngInput.text.clear()
                timeButton.text = "Select Alert Time"
                ringtoneButton.text = "Select Ringtone"
                selectedRingtoneUri = null
                
                startLocationService()
            } else {
                Toast.makeText(this, "Please fill all fields", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun stopAlarm() {
        val stopIntent = Intent(this, LocationService::class.java).apply {
            action = LocationService.ACTION_STOP_ALARM
        }
        startService(stopIntent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Stop alarm if any key is pressed (Volume keys, Back button, etc.)
        stopAlarm()
        return super.onKeyDown(keyCode, event)
    }

    private fun scheduleAlarm(alert: LocationAlert) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            alert.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                alert.targetTimeInMillis,
                pendingIntent
            )
        } else {
            alarmManager.setExact(
                AlarmManager.RTC_WAKEUP,
                alert.targetTimeInMillis,
                pendingIntent
            )
        }
    }

    private fun cancelAlarm(alert: LocationAlert) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, AlarmReceiver::class.java)
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            alert.hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
        }
    }

    private fun startLocationService() {
        val serviceIntent = Intent(this, LocationService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
    }

    private fun saveAlerts() {
        val sharedPreferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = Gson().toJson(alertsList)
        sharedPreferences.edit().putString(ALERTS_KEY, json).apply()
    }

    private fun loadAlerts() {
        val sharedPreferences = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val json = sharedPreferences.getString(ALERTS_KEY, null)
        if (json != null) {
            val type = object : TypeToken<MutableList<LocationAlert>>() {}.type
            alertsList = Gson().fromJson(json, type)
        }
    }

    private fun updateAlertsDisplay() {
        val container = findViewById<LinearLayout>(R.id.alerts_container)
        val emptyText = findViewById<TextView>(R.id.empty_text)
        val nameInput = findViewById<EditText>(R.id.name_input)
        val latInput = findViewById<EditText>(R.id.lat_input)
        val lngInput = findViewById<EditText>(R.id.lng_input)
        val timeButton = findViewById<Button>(R.id.time_button)
        val ringtoneButton = findViewById<Button>(R.id.ringtone_button)
        val addAlertButton = findViewById<Button>(R.id.add_alert_button)
        
        container?.removeAllViews()

        if (alertsList.isEmpty()) {
            emptyText?.visibility = View.VISIBLE
            return
        } else {
            emptyText?.visibility = View.GONE
        }

        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

        for (i in alertsList.indices) {
            val alert = alertsList[i]
            val itemView = LayoutInflater.from(this).inflate(android.R.layout.simple_list_item_2, container, false)
            val text1 = itemView.findViewById<TextView>(android.R.id.text1)
            val text2 = itemView.findViewById<TextView>(android.R.id.text2)
            
            val status = if (alert.isTriggered) "Done" else "Pending"
            text1.text = "📍 ${alert.name} [$status]"
            text2.text = "Time: ${timeFormat.format(alert.targetTimeInMillis)} | Lat: ${alert.lat}, Lng: ${alert.lng}"
            
            itemView.setOnClickListener {
                editingIndex = i
                nameInput.setText(alert.name)
                latInput.setText(alert.lat.toString())
                lngInput.setText(alert.lng.toString())
                selectedTimeCalendar.timeInMillis = alert.targetTimeInMillis
                timeButton.text = "Time Set: ${timeFormat.format(selectedTimeCalendar.time)}"
                selectedRingtoneUri = if (alert.ringtoneUri != null) Uri.parse(alert.ringtoneUri) else null
                ringtoneButton.text = if (selectedRingtoneUri != null) {
                    val ringtoneName = RingtoneManager.getRingtone(this, selectedRingtoneUri).getTitle(this)
                    "Ringtone: $ringtoneName"
                } else {
                    "Select Ringtone"
                }
                addAlertButton.text = "Update Alert"
            }

            itemView.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Delete Alert")
                    .setMessage("Are you sure you want to delete '${alert.name}'?")
                    .setPositiveButton("Delete") { _, _ ->
                        cancelAlarm(alertsList[i])
                        alertsList.removeAt(i)
                        saveAlerts()
                        updateAlertsDisplay()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            }
            container?.addView(itemView)
        }
    }

    private fun requestPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        
        val missingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 1001)
        } else {
            startLocationService()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startLocationService()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(LocationService.ACTION_ALERT_TRIGGERED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(alertReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(alertReceiver, filter)
        }
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(alertReceiver)
    }
}