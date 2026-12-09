package com.example.btkeyboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 10/11: BLUETOOTH + BLUETOOTH_ADMIN are install-time permissions (declared in the manifest);
 *                only ACCESS_FINE_LOCATION is requested at runtime.
 * Android 12+:   BLUETOOTH_CONNECT / SCAN / ADVERTISE are runtime permissions.
 *                BLUETOOTH_CONNECT is the one HID actually needs.
 */
object Permissions {

    fun all(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun missing(ctx: Context): List<String> = all().filter { !granted(ctx, it) }

    /** Permission required to talk to HID at all. */
    fun hasCore(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(ctx, Manifest.permission.BLUETOOTH_CONNECT) else true

    fun hasAdvertise(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) granted(ctx, Manifest.permission.BLUETOOTH_ADVERTISE) else true

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
}
