package ru.sibsiu.meshchat.transport

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings

object RadioEnvironment {

    fun apply(context: Context, base: TransportStatus): TransportStatus = base.copy(
        bluetooth = bluetooth(context),
        location = location(context),
        network = network(context),
    )

    private fun bluetooth(context: Context): String {
        if (Build.VERSION.SDK_INT >= 31 &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return "нет разрешения BLUETOOTH_CONNECT"
        }
        return try {
            val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = manager?.adapter
            when {
                adapter == null -> "нет адаптера Bluetooth"
                adapter.isEnabled -> "включён"
                else -> "выключен — включите Bluetooth"
            }
        } catch (e: Exception) {
            "неизвестно"
        }
    }

    private fun location(context: Context): String = try {
        @Suppress("DEPRECATION")
        val enabled = if (Build.VERSION.SDK_INT >= 28) {
            (context.getSystemService(Context.LOCATION_SERVICE) as LocationManager).isLocationEnabled
        } else {
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            ) != Settings.Secure.LOCATION_MODE_OFF
        }
        if (enabled) "включена" else "выключена — BLE-поиск может не работать"
    } catch (e: Exception) {
        "неизвестно"
    }

    private fun network(context: Context): String = try {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = manager.activeNetwork?.let { manager.getNetworkCapabilities(it) }
        when {
            caps == null -> "нет подключения"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "есть"
        }
    } catch (e: Exception) {
        "неизвестно"
    }
}
