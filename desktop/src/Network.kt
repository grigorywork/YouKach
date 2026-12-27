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
