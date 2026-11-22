package ru.sibsiu.meshchat.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class BleMeshTransport(
    context: Context,
    private val serviceName: String,
    private val localTag: ByteArray,
    private val onPayload: (ByteArray) -> Unit,
    private val onStatus: (TransportStatus) -> Unit,
    private val onConnected: () -> Unit,
    private val onLog: (String) -> Unit,
) : MeshTransport {

    private class Link(val socket: BluetoothSocket, val output: OutputStream) {
        val key: String get() = socket.remoteDevice?.address ?: socket.hashCode().toString()
    }

    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val handler = Handler(Looper.getMainLooper())

    private val running = AtomicBoolean(false)
    private val links = ConcurrentHashMap<String, Link>()

    private val sightings = ConcurrentHashMap<String, BleAdvertCodec.Advert>()

    private val firstSeen = ConcurrentHashMap<String, Long>()

    private val nextAttemptAt = ConcurrentHashMap<String, Long>()

    private val failures = ConcurrentHashMap<String, Int>()

    private val connecting = ConcurrentHashMap.newKeySet<String>()

    private var foreignAdverts = 0

    private var advRetryCount = 0
    private var scanRetryCount = 0

    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var serverSocket: BluetoothServerSocket? = null

    @Volatile
    private var psm: Int = 0

    @Volatile
    private var advState = "выключено"

    @Volatile
    private var scanState = "выключено"

    @Volatile
    private var lastError: String? = null

    override fun start() {
        if (!running.compareAndSet(false, true)) return
        lastError = null
        advRetryCount = 0
        scanRetryCount = 0
        if (adapter == null) {
            fail("Радио", "на устройстве нет Bluetooth")
            return
        }
        if (!hasPermissions()) {
            fail("Разрешения", "нет BLUETOOTH_SCAN / CONNECT / ADVERTISE")
            return
        }
        if (!adapter.isEnabled) {
            fail("Радио", "Bluetooth выключен — включите его")
            return
        }

        startServer()
        startAdvertising()
        startScanning()
        publish()
    }

    private fun hasPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val pm = appContext
        return pm.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED &&
            pm.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED &&
            pm.checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) ==
            PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission")
    private fun startServer() {
        try {
            val server = adapter?.listenUsingInsecureL2capChannel() ?: run {
                fail("Приём", "L2CAP-сервер не создан")
                return
            }
            val serverPsm = server.psm
            if (serverPsm <= 0) {
                runCatching { server.close() }
                fail("Приём", "L2CAP вернул PSM=$serverPsm")
                return
            }
            serverSocket = server
            psm = serverPsm
            onLog("BLE: L2CAP-сервер открыт, PSM=${BleAdvertCodec.psmHex(serverPsm)}")
            Thread({
                while (running.get()) {
                    val client = try {
                        server.accept()
                    } catch (e: Exception) {
                        break
                    }
                    attach(client, "входящее")
                }
            }, "mesh-ble-accept").apply { isDaemon = true }.start()
        } catch (e: Exception) {

            fail("Приём", "L2CAP недоступен: ${e.message ?: e.toString()}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val adv = adapter?.bluetoothLeAdvertiser
        if (adv == null) {
            advState = "не поддерживается"
            fail("Оповещение", "устройство не умеет BLE-рекламу")
            return
        }
        if (psm <= 0) {
            advState = "ошибка"
            fail("Оповещение", "нет PSM — L2CAP-сервер не открыт")
            return
        }
        advertiser = adv
        advState = "запуск…"
        publish()

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)

            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceData(
                ParcelUuid(SERVICE_UUID),
                BleAdvertCodec.encode(BleAdvertCodec.VERSION, localTag, psm),
            )
            .setIncludeDeviceName(false)
            .build()

        adv.startAdvertising(settings, data, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun startScanning() {
        val sc = adapter?.bluetoothLeScanner
        if (sc == null) {
            scanState = "не поддерживается"
            fail("Поиск", "устройство не умеет BLE-сканирование")
            return
        }
        scanner = sc
        scanState = "запуск…"
        publish()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        try {
            sc.startScan(emptyList(), settings, scanCallback)
            scanState = "включено"
            publish()
        } catch (e: Exception) {
            scanState = "ошибка"
            fail("Поиск", e.message ?: e.toString())
        }
    }

    @SuppressLint("MissingPermission")
    private fun attach(socket: BluetoothSocket, label: String) {
        val link = try {
            Link(socket, socket.outputStream)
        } catch (e: Exception) {
            runCatching { socket.close() }
            return
        }
        val key = link.key
        links.put(key, link)?.let { runCatching { it.socket.close() } }
        onLog("BLE: соединение установлено ($label)")
        publish()
        onConnected()
        Thread({ readLoop(link) }, "mesh-ble-read-$key").apply { isDaemon = true }.start()
    }

    private fun readLoop(link: Link) {
        try {
            val input: InputStream = link.socket.inputStream
            while (running.get()) {
                val frame = FrameCodec.readFrame(input) ?: break
                onPayload(frame)
            }
        } catch (e: Exception) {
            if (running.get()) lastError = "Приём данных — ${e.message}"
        } finally {
            links.remove(link.key)
            runCatching { link.socket.close() }
            onLog("BLE: разрыв соединения")
            publish()
        }
    }

    override fun broadcast(packetBytes: ByteArray): Boolean {
        if (links.isEmpty()) return false
        var sent = 0
        for (link in links.values.toList()) {
            try {
                FrameCodec.writeFrame(link.output, packetBytes)
                sent++
            } catch (e: Exception) {
                links.remove(link.key)
                runCatching { link.socket.close() }
                lastError = "Отправка — ${e.message}"
            }
        }
        publish()
        return sent > 0
    }

    private fun tryConnect() {
        val now = SystemClock.elapsedRealtime()
        for ((mac, advert) in sightings.toList()) {
            if (links.containsKey(mac) || mac in connecting) continue
            val notBefore = nextAttemptAt[mac] ?: 0L
            if (now < notBefore) continue
            if (advert.psm <= 0) continue

            val iAmInitiator = BleAdvertCodec.compareTags(localTag, advert.tag) > 0
            val waited = now - (firstSeen[mac] ?: now)
            if (!iAmInitiator && waited < FALLBACK_MS) continue

            connecting.add(mac)
            nextAttemptAt[mac] = now + backoffFor(mac)
            Thread({ connectTo(mac, advert.psm) }, "mesh-ble-connect-$mac")
                .apply { isDaemon = true }.start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectTo(mac: String, peerPsm: Int) {
        var socket: BluetoothSocket? = null
        try {
            val device: BluetoothDevice = adapter?.getRemoteDevice(mac) ?: return
            onLog("BLE: соединяюсь с $mac (PSM=${BleAdvertCodec.psmHex(peerPsm)})…")

            socket = device.createInsecureL2capChannel(peerPsm)
            socket.connect()
            attach(socket, mac)
        } catch (e: Exception) {
            runCatching { socket?.close() }
            failures[mac] = (failures[mac] ?: 0) + 1
            lastError = "Соединение с $mac — ${e.message}"
            onLog("BLE: не удалось соединиться с $mac (${e.message})")
            publish()
        } finally {
            connecting.remove(mac)
        }
    }

    private fun backoffFor(mac: String): Long {
        val n = (failures[mac] ?: 0).coerceAtMost(4)
        return (RETRY_BASE_MS shl n).coerceAtMost(MAX_BACKOFF_MS)
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        if (!running.compareAndSet(true, false)) return
        handler.removeCallbacksAndMessages(null)
        advRetryCount = 0
        scanRetryCount = 0
        runCatching { advertiser?.stopAdvertising(advertiseCallback) }
        runCatching { scanner?.stopScan(scanCallback) }
        runCatching { serverSocket?.close() }
        advertiser = null
        scanner = null
        serverSocket = null
        psm = 0
        links.values.forEach { runCatching { it.socket.close() } }
        links.clear()
        sightings.clear()
        firstSeen.clear()
        nextAttemptAt.clear()
        failures.clear()
        advState = "выключено"
        scanState = "выключено"
        publish()
        onLog("BLE: радио остановлено")
    }

    override fun restart() {
        stop()
        Thread.sleep(400)
        start()
    }

    private fun publish() {
        onStatus(
            TransportStatus(
                advertising = advState,
                discovering = scanState,
                discovered = sightings.size,
                connected = links.size,
                lastError = lastError,
            )
        )
    }

    private fun fail(prefix: String, text: String) {
        val message = "$prefix — $text"

        if (lastError != message) onLog("$prefix: $text")
        lastError = message
        publish()
    }

    private val advRetry = object : Runnable {
        override fun run() {
            if (!running.get()) return
            if (!advState.startsWith("ошибка")) return
            if (advRetryCount <= 2 || advRetryCount % 5 == 0) {
                onLog("Повторяю запуск оповещения (попытка ${advRetryCount + 1})…")
            }
            startAdvertising()
        }
    }

    private val scanRetry = object : Runnable {
        override fun run() {
            if (!running.get()) return
            if (!scanState.startsWith("ошибка")) return
            if (scanRetryCount <= 2 || scanRetryCount % 5 == 0) {
                onLog("Повторяю запуск поиска (попытка ${scanRetryCount + 1})…")
            }
            startScanning()
        }
    }

    private fun scheduleAdvRetry() {
        advRetryCount++
        val delay = (START_RETRY_MS shl (advRetryCount - 1).coerceAtMost(3))
            .coerceAtMost(MAX_START_RETRY_MS)
        handler.removeCallbacks(advRetry)
        handler.postDelayed(advRetry, delay)
    }

    private fun scheduleScanRetry(baseDelay: Long = START_RETRY_MS) {
        scanRetryCount++
        val delay = (baseDelay shl (scanRetryCount - 1).coerceAtMost(3))
            .coerceAtMost(MAX_START_RETRY_MS)
        handler.removeCallbacks(scanRetry)
        handler.postDelayed(scanRetry, delay)
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            handler.removeCallbacks(advRetry)
            advRetryCount = 0
            advState = "включено"
            if (lastError?.startsWith("Оповещение") == true) lastError = null
            publish()
            onLog(
                "BLE: оповещение включено (метка ${BleAdvertCodec.toHex(localTag)}, " +
                    "PSM=${BleAdvertCodec.psmHex(psm)})"
            )
        }

        override fun onStartFailure(errorCode: Int) {

            if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED) {
                advState = "включено"
                publish()
                return
            }
            advState = "ошибка $errorCode"
            fail("Оповещение", "код $errorCode")
            scheduleAdvRetry()
        }
    }

    @SuppressLint("MissingPermission")
    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val record = result?.scanRecord ?: return
            val device = result.device ?: return
            val payload = record.getServiceData(ParcelUuid(SERVICE_UUID))
            if (payload == null) {

                foreignAdverts++
                if (foreignAdverts == 1 || foreignAdverts % 500 == 0) {
                    onLog("BLE: вижу чужие рекламы ($foreignAdverts) — сканирование работает")
                }
                return
            }
            val advert = BleAdvertCodec.decode(payload) ?: return

            if (BleAdvertCodec.compareTags(advert.tag, localTag) == 0) return

            val mac = device.address ?: return
            val previous = sightings.put(mac, advert)
            if (previous == null) {
                firstSeen[mac] = SystemClock.elapsedRealtime()
                onLog(
                    "BLE: обнаружен узел $mac (метка ${BleAdvertCodec.toHex(advert.tag)}, " +
                        "PSM=${BleAdvertCodec.psmHex(advert.psm)})"
                )
            }
            publish()
            tryConnect()
        }

        override fun onScanFailed(errorCode: Int) {
            if (errorCode == ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                scanState = "включено"
                publish()
                return
            }
            scanState = "ошибка $errorCode"
            fail("Поиск", "код $errorCode")

            val base = if (errorCode == ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY) {
                30_000L
            } else {
                START_RETRY_MS
            }
            scheduleScanRetry(base)
        }
    }

    companion object {

        val SERVICE_UUID: UUID = UUID.fromString("6d657368-6368-6174-0001-000000000001")

        private const val RETRY_BASE_MS = 3_000L
        private const val MAX_BACKOFF_MS = 30_000L
        private const val FALLBACK_MS = 6_000L
        private const val START_RETRY_MS = 1_500L
        private const val MAX_START_RETRY_MS = 8_000L
    }
}
