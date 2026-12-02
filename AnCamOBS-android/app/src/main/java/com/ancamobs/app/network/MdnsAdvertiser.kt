package com.ancamobs.app.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log

/**
 * Broadcasts _ancamobs._tcp. over mDNS (NSD) so AnCamOBS-plugin in OBS Studio
 * automatically discovers this Android phone on the local Wi-Fi network.
 */
class MdnsAdvertiser(context: Context) {

    companion object {
        private const val TAG = "AnCamMdns"
        const val SERVICE_TYPE = "_ancamobs._tcp."
    }

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null

    fun start(port: Int) {
        stop()

        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "AnCamOBS-${Build.MODEL}".replace(" ", "_")
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("name", deviceName)
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i(TAG, "mDNS registered: ${info.serviceName} on port $port ($deviceName)")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS registration failed: code=$errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                Log.i(TAG, "mDNS unregistered: ${info.serviceName}")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS unregistration failed: code=$errorCode")
            }
        }

        try {
            registrationListener = listener
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start mDNS: ${e.message}")
            registrationListener = null
        }
    }

    fun stop() {
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            nsdManager.unregisterService(listener)
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping mDNS: ${e.message}")
        }
    }
}
