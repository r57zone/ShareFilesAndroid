package com.r57zone.sharefiles

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.NetworkInterface

/** Storage access and network helper functions. */
object Storage {

    /** Full file access (Android 11+: "All files access"). */
    fun hasAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private val lanPrefixes = listOf("wlan", "swlan", "ap", "eth", "rndis", "usb", "br")
    private val skipPrefixes = listOf("rmnet", "ccmni", "tun", "ppp", "dummy", "v4-", "clat", "p2p", "lo", "tap")

    /**
     * Addresses at which other devices on the network can reach the server: Wi-Fi, hotspot, LAN.
     * Mobile data, VPN and internal interfaces are hidden.
     */
    fun ipv4Addresses(): List<String> = try {
        val up = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
        fun addrs(list: List<NetworkInterface>) = list
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
        val preferred = addrs(up.filter { n -> lanPrefixes.any { n.name.lowercase().startsWith(it) } })
        if (preferred.isNotEmpty()) preferred
        else addrs(up.filter { n -> skipPrefixes.none { n.name.lowercase().startsWith(it) } })
    } catch (e: Exception) {
        emptyList()
    }

    /**
     * MAC address of the network interface with this IP. From Android 10/11 the system hides
     * the hardware address from apps; in that case (or for placeholder addresses) null is returned.
     */
    fun macOf(ip: String): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .firstOrNull { ni -> ni.inetAddresses.toList().any { it.hostAddress == ip } }
            ?.hardwareAddress
            ?.takeIf { it.size == 6 && it.any { b -> b.toInt() != 0 } }
            ?.joinToString(":") { "%02X".format(it) }
            ?.takeIf { it != "02:00:00:00:00:00" }
    } catch (e: Exception) {
        null
    }
}
