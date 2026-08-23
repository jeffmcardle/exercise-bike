package com.shamsway.omni

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * BLE client for the standard Heart Rate Profile — service 0x180D,
 * Heart Rate Measurement characteristic 0x2A37 (notify).
 *
 * This is a published spec, unlike the bike's protocol: anything that
 * broadcasts heart rate (a Fitbit Air with "Share heart rate" on, a Polar or
 * Garmin strap) speaks it. The phone holds this connection alongside the
 * console's — the one-central-at-a-time constraint is the console's, not the
 * phone's.
 *
 * Notify-only, so none of [OmniBle]'s command machinery exists here. The whole
 * exchange is: connect, subscribe, and read BPM out of each notification.
 */
@SuppressLint("MissingPermission")
class HrBle(private val context: Context) {

    enum class State { IDLE, SCANNING, CONNECTING, CONNECTED, DISCONNECTED }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state

    /**
     * Latest reading. Null when disconnected, before the first notification,
     * or when the sensor reports 0 (its "no contact" value) — never a stale
     * number dressed up as live data.
     */
    private val _bpm = MutableStateFlow<Int?>(null)
    val bpm: StateFlow<Int?> = _bpm

    var onDeviceFound: ((BluetoothDevice, Int) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var device: BluetoothDevice? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Set by [disconnect] so a user-initiated drop is not "fixed" by the
     *  reconnect path below. */
    private var userDisconnected = false

    /** Cache-refresh + rediscover attempts this connection; see
     *  [onServicesDiscovered] for why the first discovery can lie. */
    private var discoveryRetries = 0

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // ---- Scanning ---------------------------------------------------------

    private var scanCb: ScanCallback? = null

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        _state.value = State.SCANNING
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                onDeviceFound?.invoke(result.device, result.rssi)
            }

            override fun onScanFailed(errorCode: Int) {
                _state.value = State.IDLE
            }
        }
        scanCb = cb
        scanner.startScan(listOf(filter), settings, cb)
    }

    fun stopScan() {
        scanCb?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
        scanCb = null
        if (_state.value == State.SCANNING) _state.value = State.IDLE
    }

    // ---- Connection -------------------------------------------------------

    /** First, user-initiated connection to a device found by [startScan].
     *  Direct (autoConnect = false): an autoConnect attempt has no timeout, so
     *  a first pairing that silently waits forever just feels broken. */
    fun connect(dev: BluetoothDevice) {
        stopScan()
        open(dev, autoConnect = false)
    }

    /**
     * Reconnect to a previously paired address — no scan. autoConnect = true
     * hands the retry loop to the stack: the connection comes up whenever the
     * watch is next in range and advertising, however long that takes.
     */
    fun reconnect(address: String) {
        val dev = try {
            adapter?.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            null
        } ?: return
        open(dev, autoConnect = true)
    }

    private fun open(dev: BluetoothDevice, autoConnect: Boolean) {
        userDisconnected = false
        discoveryRetries = 0
        device = dev
        gatt?.close()
        _state.value = State.CONNECTING
        gatt = dev.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        userDisconnected = true
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        device = null
        _bpm.value = null
        _state.value = State.IDLE
    }

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "connection newState=$newState status=$status")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> g.discoverServices()
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _bpm.value = null
                    val dev = device
                    if (!userDisconnected && dev != null) {
                        // Watch walked out of range or dropped the link. Reopen
                        // with autoConnect so it comes back on its own — this
                        // callback fires once per drop, not in a loop, so there
                        // is nothing to throttle.
                        g.close()
                        gatt = dev.connectGatt(
                            context, true, this, BluetoothDevice.TRANSPORT_LE
                        )
                        _state.value = State.CONNECTING
                    } else {
                        _state.value = State.DISCONNECTED
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            Log.d(TAG, "services (status=$status): " +
                g.services.joinToString { it.uuid.toString().substring(4, 8) })
            val ch = g.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
            if (ch == null) {
                // Seen on hardware with a Fitbit Air: the Fitbit app already
                // holds a link to the watch, so our connect attaches to that
                // ACL in ~1 ms and "discovery" answers from the stack's cached
                // GATT db in ~6 ms — a db cached before "Share heart rate" was
                // ever enabled, which therefore has no 0x180D in it. The fix is
                // the standard one every BLE library ships: the hidden
                // BluetoothGatt#refresh() drops the cache, then discover again
                // for real.
                if (discoveryRetries++ < MAX_DISCOVERY_RETRIES && refreshCache(g)) {
                    Log.d(TAG, "no HR service — cache refreshed, rediscovering " +
                        "($discoveryRetries/$MAX_DISCOVERY_RETRIES)")
                    // A beat for the stack to finish invalidating; an immediate
                    // discoverServices can still answer from the old cache.
                    handler.postDelayed({ if (gatt === g) g.discoverServices() }, 800)
                    return
                }
                // Genuinely no measurement characteristic — nothing to
                // subscribe to, so give up rather than sit connected and
                // silent. (If the watch needs an on-watch confirmation first,
                // the settings sheet's Connect button is the retry.)
                Log.w(TAG, "no HR service after $discoveryRetries retries; giving up")
                userDisconnected = true
                g.disconnect()
                g.close()
                gatt = null
                _state.value = State.DISCONNECTED
                return
            }
            g.setCharacteristicNotification(ch, true)
            ch.getDescriptor(Omni.CCCD)?.let { cccd ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(cccd)
                }
            }
            _state.value = State.CONNECTED
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            d: BluetoothGattDescriptor,
            status: Int,
        ) {
            // Nothing waits on this; logged because a non-zero status here is
            // how an encryption/bonding requirement would announce itself
            // (GATT_INSUFFICIENT_AUTHENTICATION = 5, _ENCRYPTION = 15).
            Log.d(TAG, "CCCD write status=$status")
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (ch.uuid == HR_MEASUREMENT) _bpm.value = parseBpm(value)
        }

        @Deprecated("Pre-33 callback")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            if (ch.uuid == HR_MEASUREMENT) _bpm.value = parseBpm(ch.value ?: ByteArray(0))
        }
    }

    /** Hidden API, but the workaround the whole BLE ecosystem runs on. False
     *  if the platform ever actually blocks it, and the caller just bails the
     *  way it always did. */
    private fun refreshCache(g: BluetoothGatt): Boolean = try {
        g.javaClass.getMethod("refresh").invoke(g) == true
    } catch (e: Exception) {
        Log.w(TAG, "gatt refresh unavailable: $e")
        false
    }

    companion object {
        private const val TAG = "shamsway.hr"
        private const val MAX_DISCOVERY_RETRIES = 2

        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")

        /**
         * Heart Rate Measurement (0x2A37): byte 0 is flags. Flag bit 0 picks
         * the BPM width — clear means u8 at byte 1, set means u16 LE at bytes
         * 1-2. Sensor-contact bits, energy expended and RR intervals follow;
         * none of them are wanted here.
         */
        fun parseBpm(value: ByteArray): Int? {
            if (value.isEmpty()) return null
            val wide = value[0].toInt() and 0x01 != 0
            val bpm = when {
                wide && value.size >= 3 ->
                    (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
                !wide && value.size >= 2 -> value[1].toInt() and 0xFF
                else -> return null
            }
            return bpm.takeIf { it > 0 }
        }
    }
}
