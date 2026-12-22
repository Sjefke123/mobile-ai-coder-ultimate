package com.mobileaicoder.util

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Network clients for the whole app. If the phone's own DNS cannot find a host ("Unable to resolve host" — private DNS, a DNS filter,
 * a VPN or a flaky router), the lookup is retried through encrypted DNS (Cloudflare, then Google). Normal lookups are unchanged.
 */
object Net {
    private fun doh(url: String, vararg boot: String) = DnsOverHttps.Builder().client(OkHttpClient()).url(url.toHttpUrl())
        .bootstrapDnsHosts(boot.map { InetAddress.getByName(it) }).build()   // IP literals: no DNS needed to reach the resolver
    private val cloudflare by lazy { doh("https://cloudflare-dns.com/dns-query", "1.1.1.1", "1.0.0.1") }
    private val google by lazy { doh("https://dns.google/dns-query", "8.8.8.8", "8.8.4.4") }

    val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = lookupWith(hostname, { Dns.SYSTEM.lookup(it) }, listOf({ h -> cloudflare.lookup(h) }, { h -> google.lookup(h) }))
    }

    /** System lookup first; on UnknownHostException the fallbacks in order; the original error is reported if all fail. */
    fun lookupWith(host: String, system: (String) -> List<InetAddress>, fallbacks: List<(String) -> List<InetAddress>>): List<InetAddress> {
        try { return system(host) } catch (first: UnknownHostException) {
            for (f in fallbacks) { try { val r = f(host); if (r.isNotEmpty()) return r } catch (_: Exception) { } }
            throw first
        }
    }

    fun builder(): OkHttpClient.Builder = OkHttpClient.Builder().dns(dns)
    fun client(): OkHttpClient = builder().build()

    /** Plain-language version of a network error. */
    fun explain(message: String?): String = when {
        message == null -> "Network problem"
        message.contains("Unable to resolve host", true) || message.contains("No address associated", true) -> "The phone could not find the server. Check your internet, Private DNS, VPN or ad-blocker and try again."
        message.contains("timeout", true) -> "The connection timed out. Try again on a better connection."
        else -> message
    }
}
