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
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * BLE transport for the Omni console.
 *
 * One command exchange is: write to CHAR_COMMAND, wait for the CHAR_ACK
 * notification, honour the busy bit (ack[2] and 1) by re-reading ACK, then read
 * the response from CHAR_DATA. Live telemetry arrives independently as
 * notifications on CHAR_EVENT and needs no request.
 *
 * Note the two paths cannot run concurrently: a history sync monopolises the
 * command/ack/data cycle, and live frames only appear while a workout runs.
 */
@SuppressLint("MissingPermission")
class OmniBle(private val context: Context) {

    enum class State { IDLE, SCANNING, CONNECTING, CONNECTED, DISCONNECTED }

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state

    private val _status = MutableStateFlow("Idle")
    val status: StateFlow<String> = _status

    /** Console state from event 0x09: 1 = workout running, 0 = idle. */
    private val _consoleState = MutableStateFlow<Int?>(null)
    val consoleState: StateFlow<Int?> = _consoleState

    var onLive: ((Omni.Event.Live) -> Unit)? = null
    var onDeviceFound: ((BluetoothDevice, Int, String?) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var ackChar: BluetoothGattCharacteristic? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var eventChar: BluetoothGattCharacteristic? = null

    private val ioLock = Mutex()
    private var ackWaiter: CompletableDeferred<ByteArray>? = null
    private var readWaiter: CompletableDeferred<ByteArray>? = null
    private var writeWaiter: CompletableDeferred<Boolean>? = null
    private var servicesWaiter: CompletableDeferred<Boolean>? = null
    private var descriptorWaiter: CompletableDeferred<Boolean>? = null

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // ---- Scanning ---------------------------------------------------------

    private var scanCb: ScanCallback? = null

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: run {
            _status.value = "Bluetooth is off"
            return
        }
        _state.value = State.SCANNING
        _status.value = "Scanning…"
        val filters = Omni.MACHINE_SERVICES.keys.map {
            ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build()
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val label = result.scanRecord?.serviceUuids
                    ?.firstNotNullOfOrNull { Omni.MACHINE_SERVICES[it.uuid] }
                onDeviceFound?.invoke(result.device, result.rssi, label)
            }

            override fun onScanFailed(errorCode: Int) {
                _status.value = "Scan failed ($errorCode)"
                _state.value = State.IDLE
            }
        }
        scanCb = cb
        scanner.startScan(filters, settings, cb)
    }

    fun stopScan() {
        scanCb?.let { adapter?.bluetoothLeScanner?.stopScan(it) }
        scanCb = null
        if (_state.value == State.SCANNING) _state.value = State.IDLE
    }

    // ---- Connection -------------------------------------------------------

    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                _status.value = "Discovering services…"
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _state.value = State.DISCONNECTED
                _status.value = "Disconnected"
                cleanup()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            for (svc in g.services) {
                svc.getCharacteristic(Omni.CHAR_COMMAND)?.let { cmdChar = it }
                svc.getCharacteristic(Omni.CHAR_ACK)?.let { ackChar = it }
                svc.getCharacteristic(Omni.CHAR_DATA)?.let { dataChar = it }
                svc.getCharacteristic(Omni.CHAR_EVENT)?.let { eventChar = it }
            }
            servicesWaiter?.complete(cmdChar != null && dataChar != null)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray
        ) = handleNotify(ch.uuid, value)

        @Deprecated("Pre-33 callback")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            handleNotify(ch.uuid, ch.value ?: ByteArray(0))
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            readWaiter?.complete(value)
        }

        @Deprecated("Pre-33 callback")
        override fun onCharacteristicRead(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            status: Int
        ) {
            @Suppress("DEPRECATION")
            readWaiter?.complete(ch.value ?: ByteArray(0))
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            ch: BluetoothGattCharacteristic,
            status: Int
        ) {
            writeWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            d: BluetoothGattDescriptor,
            status: Int
        ) {
            descriptorWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }
    }

    private fun handleNotify(uuid: java.util.UUID, value: ByteArray) {
        when (uuid) {
            Omni.CHAR_ACK -> ackWaiter?.complete(value)
            Omni.CHAR_EVENT -> when (val ev = Omni.parseEvent(value)) {
                is Omni.Event.Live -> onLive?.invoke(ev)
                is Omni.Event.ConsoleState -> _consoleState.value = ev.state
                else -> {}
            }
            else -> {}
        }
    }

    suspend fun connect(device: BluetoothDevice): Boolean {
        stopScan()
        _state.value = State.CONNECTING
        _status.value = "Connecting…"
        servicesWaiter = CompletableDeferred()
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        val ok = try {
            withTimeout(20_000) { servicesWaiter!!.await() }
        } catch (e: TimeoutCancellationException) {
            false
        }
        if (!ok) {
            _status.value = "Could not find the Omni characteristics"
            disconnect()
            return false
        }
        // ACK drives the command cycle; EVENT carries live telemetry. The
        // original app subscribed to ACK only and so never saw live data.
        ackChar?.let { enableNotifications(it) }
        eventChar?.let { enableNotifications(it) }
        _state.value = State.CONNECTED
        _status.value = "Connected"
        return true
    }

    private suspend fun enableNotifications(ch: BluetoothGattCharacteristic) {
        val g = gatt ?: return
        g.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(Omni.CCCD) ?: return
        descriptorWaiter = CompletableDeferred()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            g.writeDescriptor(cccd)
        }
        try {
            withTimeout(5_000) { descriptorWaiter!!.await() }
        } catch (e: TimeoutCancellationException) {
            // Some consoles never ack the descriptor; notifications still work.
        }
    }

    fun disconnect() {
        gatt?.disconnect()
        gatt?.close()
        cleanup()
        _state.value = State.DISCONNECTED
    }

    private fun cleanup() {
        gatt = null
        cmdChar = null; ackChar = null; dataChar = null; eventChar = null
        ackWaiter?.cancel(); readWaiter?.cancel()
    }

    // ---- Command cycle ----------------------------------------------------

    /** Send one command record and return the response record. */
    suspend fun command(packet: ByteArray, expectCmd: Int? = null): ByteArray =
        ioLock.withLock {
            val g = gatt ?: throw Omni.OmniException("not connected")
            val cmd = cmdChar ?: throw Omni.OmniException("no command characteristic")
            val data = dataChar ?: throw Omni.OmniException("no data characteristic")

            ackWaiter = CompletableDeferred()
            writeWaiter = CompletableDeferred()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(cmd, packet, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            } else {
                @Suppress("DEPRECATION")
                cmd.value = packet
                @Suppress("DEPRECATION")
                cmd.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                g.writeCharacteristic(cmd)
            }

            var ack = try {
                withTimeout(8_000) { ackWaiter!!.await() }
            } catch (e: TimeoutCancellationException) {
                throw Omni.OmniException("console never ACKed")
            }

            // Busy bit: keep re-reading ACK until it clears.
            var guard = 0
            while (ack.size > 2 && (ack[2].toInt() and 0x01) != 0 && guard++ < 16) {
                delay(500)
                ack = readChar(ackChar!!)
            }

            val response = readChar(data)
            Omni.checkResponse(response, expectCmd)
            response
        }

    private suspend fun readChar(ch: BluetoothGattCharacteristic): ByteArray {
        val g = gatt ?: throw Omni.OmniException("not connected")
        readWaiter = CompletableDeferred()
        g.readCharacteristic(ch)
        return try {
            withTimeout(8_000) { readWaiter!!.await() }
        } catch (e: TimeoutCancellationException) {
            throw Omni.OmniException("read timed out")
        }
    }

    suspend fun getUser(userIndex: Int): Omni.UserData =
        Omni.parseUser(command(Omni.cmdGetUserData(userIndex), Omni.CMD_GET_USER_DATA))

    suspend fun getWorkout(userIndex: Int, recordIndex: Int): Omni.Workout =
        Omni.parseWorkout(
            command(Omni.cmdGetWorkoutData(userIndex, recordIndex), Omni.CMD_GET_WORKOUT_DATA)
        )
}
