package com.example.detecteur

import android.app.Activity
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.widget.*
import java.net.*
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val ports = mapOf(554 to "RTSP", 8554 to "RTSP", 37777 to "Dahua", 34567 to "DVR/caméra")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bouton = Button(this).apply { text = "Analyser le Wi-Fi" }
        val resultat = TextView(this).apply { textSize = 16f; setTextIsSelectable(true) }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 120, 40, 40)
            addView(bouton)
            addView(resultat)
        }
        setContentView(ScrollView(this).apply { addView(page) })

        bouton.setOnClickListener {
            val ip = ipWifi()
            if (ip == null) {
                resultat.text = "Connectez-vous à un réseau Wi-Fi."
                return@setOnClickListener
            }
            bouton.isEnabled = false
            resultat.text = "Analyse en cours..."
            thread {
                val texte = try { analyser(ip) } catch (e: Exception) { "Erreur : ${e.message}" }
                runOnUiThread { resultat.text = texte; bouton.isEnabled = true }
            }
        }
    }

    private fun ipWifi(): String? {
        val cm = getSystemService(ConnectivityManager::class.java)
        val reseau = cm.activeNetwork ?: return null
        if (cm.getNetworkCapabilities(reseau)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        return cm.getLinkProperties(reseau)?.linkAddresses
            ?.map { it.address }?.firstOrNull { it is Inet4Address }?.hostAddress
    }

    // Analyse limitée aux 254 adresses voisines (/24)
    private fun analyser(monIp: String): String {
        val base = monIp.substringBeforeLast('.')
        val trouves = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
        fun noter(ip: String, indice: String) {
            trouves.getOrPut(ip) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.add(indice)
        }
        val pool = Executors.newFixedThreadPool(64)
        pool.execute { onvif { noter(it, "répond à ONVIF") } }
        for (i in 1..254) {
            val ip = "$base.$i"
            if (ip == monIp) continue
            for ((port, nom) in ports) pool.execute {
                try {
                    Socket().use { it.connect(InetSocketAddress(ip, port), 500) }
                    noter(ip, "port $port ($nom)")
                } catch (_: Exception) {}
            }
        }
        pool.shutdown()
        pool.awaitTermination(2, TimeUnit.MINUTES)
        if (trouves.isEmpty()) return "Aucun indice de caméra. Cela ne garantit pas qu'il n'y en a aucune."
        return "Caméras possibles :\n\n" + trouves.entries
            .sortedBy { it.key.substringAfterLast('.').toInt() }
            .joinToString("\n\n") { "${it.key}\n${it.value.joinToString()}" }
    }

    private fun onvif(trouve: (String) -> Unit) {
        val message = """<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID><w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>
<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body></e:Envelope>""".toByteArray()
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 3000
                s.send(DatagramPacket(message, message.size, InetAddress.getByName("239.255.255.250"), 3702))
                val fin = System.currentTimeMillis() + 5000
                while (System.currentTimeMillis() < fin) {
                    val p = DatagramPacket(ByteArray(8192), 8192)
                    s.receive(p)
                    if (String(p.data, 0, p.length).contains("NetworkVideoTransmitter"))
                        p.address.hostAddress?.let(trouve)
                }
            }
        } catch (_: Exception) {}
    }
}
