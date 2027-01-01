package com.stormlab

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID

/**
 * Read-only compatibility probe for standard Bluetooth HID over GATT.
 *
 * It deliberately does not write vendor-specific characteristics, enable unknown
 * notifications, or pretend that a G-sensor feed is available when it is not.
 */
class AirMouseActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var deviceList: LinearLayout
    private var gatt: BluetoothGatt? = null
    private val found = linkedMapOf<String, BluetoothDevice>()
    private val bluetoothManager by lazy { getSystemService(BLUETOOTH_SERVICE) as BluetoothManager }
    private val adapter by lazy { bluetoothManager.adapter }
    private val scanner by lazy { adapter?.bluetoothLeScanner }

    private val hidService = UUID.fromString("00001812-0000-1000-8000-00805f9b34fb")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 18)
        }
        root.addView(TextView(this).apply {
            text = "StormLab • Air Mouse Lab"
            textSize = 25f
        })
        root.addView(TextView(this).apply {
            text = "Read-only test for standard Bluetooth HID support on boAt Storm Call 3."
            textSize = 14f
            setPadding(0, 8, 0, 12)
        })
        root.addView(Button(this).apply {
            text = "Scan for watch"
            setOnClickListener { scanForWatch() }
        })
        root.addView(Button(this).apply {
            text = "Stop scan"
            setOnClickListener { try { scanner?.stopScan(scanCallback) } catch (_: Exception) {} }
        })
        output = TextView(this).apply {
            text = "Ready. Keep the watch nearby and awake, then scan."
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(0, 14, 0, 14)
        }
        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(output)
            addView(deviceList)
        }
        val scroll = ScrollView(this).apply { addView(scrollContent) }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)
        requestBluetoothPermissions()
    }

    private fun hasPermission(): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestBluetoothPermissions() {
        val missing = if (Build.VERSION.SDK_INT >= 31) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        } else emptyList()
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 41)
    }

    private fun scanForWatch() {
        if (!hasPermission()) {
            requestBluetoothPermissions()
            output.text = "Grant Nearby devices permission, then scan again."
            return
        }
        if (adapter?.isEnabled != true) {
            output.text = "Turn on Bluetooth in Android settings."
            return
        }
        found.clear()
        output.text = "Scanning for BLE devices…"
        try {
            scanner?.startScan(scanCallback)
                ?: run { output.text = "BLE scanner is unavailable."; return }
        } catch (e: Exception) {
            output.text = "Scan failed: ${e.message}"
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = try { device.name ?: result.scanRecord?.deviceName ?: "" } catch (_: SecurityException) { "" }
            val address = try { device.address } catch (_: SecurityException) { return }
            if (address in found) return
            found[address] = device
            runOnUiThread {
                val button = Button(this@AirMouseActivity).apply {
                    text = "${name.ifBlank { "Unnamed BLE device" }} • ${result.rssi} dBm"
                    setOnClickListener {
                        try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
                        connect(device, name.ifBlank { address })
                    }
                }
                deviceList.addView(button)
                output.append("\nFound: ${name.ifBlank { "Unnamed BLE device" }} — ${address}")
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runOnUiThread { output.text = "BLE scan failed: $errorCode" }
        }
    }

    private fun connect(device: BluetoothDevice, label: String) {
        if (!hasPermission()) {
            requestBluetoothPermissions()
            return
        }
        try {
            gatt?.close()
            output.text = "Connecting to $label…"
            gatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        runOnUiThread { output.text = "Connected to $label. Discovering standard services…" }
                        try { g.discoverServices() } catch (e: Exception) {
                            runOnUiThread { output.append("\nService discovery failed: ${e.message}") }
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        runOnUiThread { output.append("\nDisconnected (GATT status $status).") }
                    }
                }

                override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        runOnUiThread { output.append("\nGATT discovery failed: $status") }
                        return
                    }
                    val hid = g.getService(hidService)
                    val report = StringBuilder()
                    report.append("DEVICE: $label\n")
                    report.append("GATT services found: ${g.services.size}\n\n")
                    if (hid == null) {
                        report.append("STANDARD HID OVER GATT: NOT EXPOSED\n")
                        report.append("The watch did not expose the standard HID service (0x1812) in this connection.\n\n")
                        report.append("AIR-MOUSE STATUS: Not currently supported through standard BLE HID.\n")
                        report.append("The watch's motion sensor data protocol is still unknown. No vendor commands or guessed writes were sent.")
                    } else {
                        report.append("STANDARD HID OVER GATT: SERVICE FOUND\n")
                        report.append("HID characteristics:\n")
                        for (characteristic in hid.characteristics) {
                            val p = characteristic.properties
                            val flags = mutableListOf<String>()
                            if (p and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_READ != 0) flags.add("READ")
                            if (p and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE != 0) flags.add("WRITE")
                            if (p and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) flags.add("NOTIFY")
                            if (p and android.bluetooth.BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) flags.add("INDICATE")
                            report.append("• ${characteristic.uuid}: ${flags.joinToString()}\n")
                        }
                        report.append("\nHID service presence is promising, but does not prove that the watch emits mouse reports. No report subscription or writes were attempted.")
                    }
                    runOnUiThread { output.text = report.toString() }
                }
            }, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            output.text = "Connection failed: ${e.message}"
        }
    }

    override fun onDestroy() {
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        super.onDestroy()
    }
}
