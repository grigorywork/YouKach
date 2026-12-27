package ru.youkach.app

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/** Align Java's public collection reader with the system HTTPS settings used by the CLI. */
internal fun useSystemNetwork() {
    if (System.getProperty("javax.net.ssl.trustStore") == null) {
        if (windows) {
            System.setProperty("javax.net.ssl.trustStoreType", "Windows-ROOT")
            System.setProperty("javax.net.ssl.trustStore", "NONE")
        } else {
            val store = Path.of("/etc/ssl/certs/java/cacerts")
            if (Files.isRegularFile(store) && Files.isReadable(store))
                System.setProperty("javax.net.ssl.trustStore", store.toString())
        }
    }
    if (System.getProperty("https.proxyHost") != null) return
    val value = System.getenv("https_proxy") ?: System.getenv("HTTPS_PROXY") ?: return
    val proxy = runCatching { URI(value) }.getOrNull() ?: return
    if (proxy.scheme != "http" || proxy.host == null || proxy.userInfo != null) return
    System.setProperty("https.proxyHost", proxy.host)
    System.setProperty("https.proxyPort", (if (proxy.port < 0) 80 else proxy.port).toString())
    val exclude = System.getenv("no_proxy") ?: System.getenv("NO_PROXY") ?: return
    val hosts = exclude.split(',').map { it.trim() }.filter { it.matches(Regex("[a-zA-Z0-9.*-]+")) }
        .flatMap { if (it.startsWith(".")) listOf("*$it", it.drop(1)) else listOf(it) }
    if (hosts.isNotEmpty()) System.setProperty("http.nonProxyHosts", hosts.joinToString("|"))
}

// The standalone Linux downloader's bundled OpenSSL can look in a non-system prefix.
// Keep the administrator's explicit trust settings, including a custom certificate directory.
private val systemBundle by lazy {
    listOf("/etc/ssl/certs/ca-certificates.crt", "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/ca-bundle.pem", "/etc/ssl/cert.pem").firstOrNull {
        val path = Path.of(it)
        Files.isRegularFile(path) && Files.isReadable(path)
    }
}

internal fun configureDownloadTrust(environment: MutableMap<String, String>) {
    if (windows || "SSL_CERT_FILE" in environment || "SSL_CERT_DIR" in environment) return
    systemBundle?.let { environment["SSL_CERT_FILE"] = it }
}
