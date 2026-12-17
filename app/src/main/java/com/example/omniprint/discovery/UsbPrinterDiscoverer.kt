package com.example.omniprint.discovery

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.ManufacturerNormalizer
import com.example.omniprint.model.PrinterProtocol

/**
 * Discovers directly connected USB Printer Class (Base Class 7) printers via Android USB Host API
 * and listens for real-time USB OTG attach / detach / permission events.
 */
class UsbPrinterDiscoverer(
    private val context: Context
) {
    companion object {
        const val ACTION_USB_PERMISSION = "com.example.omniprint.USB_PERMISSION"
    }

    fun registerUsbEventsReceiver(onEvent: (permissionGrantedDevice: UsbDevice?) -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    UsbManager.ACTION_USB_DEVICE_ATTACHED,
                    UsbManager.ACTION_USB_DEVICE_DETACHED -> onEvent(null)
                    ACTION_USB_PERMISSION -> {
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                        }
                        onEvent(if (granted) dev else null)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(ACTION_USB_PERMISSION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.applicationContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.applicationContext.registerReceiver(receiver, filter)
        }
        return receiver
    }

    fun scanAttachedUsbPrinters(): List<DiscoveredPrinter> {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        val result = mutableListOf<DiscoveredPrinter>()

        for ((_, device) in usbManager.deviceList) {
            if (!isUsbPrinter(device)) continue
            val mfg = device.manufacturerName ?: ManufacturerNormalizer.detectManufacturer(device.productName)
            val model = device.productName ?: "USB Printer (VID:${device.vendorId.toString(16)} PID:${device.productId.toString(16)})"
            val id = "usb_${device.vendorId}_${device.productId}_${device.serialNumber ?: device.deviceName.hashCode()}"
            result.add(
                DiscoveredPrinter(
                    id = id,
                    displayName = "$mfg $model".trim(),
                    manufacturer = ManufacturerNormalizer.detectManufacturer(mfg, model),
                    model = model,
                    host = "",
                    protocolPorts = mapOf(PrinterProtocol.USB to 0),
                    usbDeviceName = device.deviceName,
                    usbVendorId = device.vendorId,
                    usbProductId = device.productId,
                    discoverySources = setOf(DiscoverySource.USB),
                    isOnline = true,
                    lastSeenMs = System.currentTimeMillis()
                )
            )
        }
        return result
    }

    fun hasPermission(usbDeviceName: String): Boolean {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return false
        val device = usbManager.deviceList[usbDeviceName] ?: return false
        return usbManager.hasPermission(device)
    }

    fun requestPermission(usbDeviceName: String) {
        val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return
        val device = usbManager.deviceList[usbDeviceName] ?: return
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE
        } else {
            0
        }
        val intent = PendingIntent.getBroadcast(
            context,
            device.deviceId,
            Intent(ACTION_USB_PERMISSION).setPackage(context.packageName),
            flags
        )
        usbManager.requestPermission(device, intent)
    }

    private fun isUsbPrinter(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_PRINTER) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_PRINTER) {
                return true
            }
        }
        return false
    }
}
