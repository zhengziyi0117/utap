package dev.netguard

import android.content.Context
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.json.JSONObject
import org.json.JSONArray

/** Real HTTPS fixture requests through adb reverse; no event injection or global trust changes. */
object PreviewRegression {
    fun run(context: Context) {
        val report=JSONObject();val results=JSONArray();report.put("requests",results)
        try {
            val certificate=File(context.filesDir,"preview-cert.pem").inputStream().use {CertificateFactory.getInstance("X.509").generateCertificate(it)}
            val keys=KeyStore.getInstance(KeyStore.getDefaultType()).apply {load(null);setCertificateEntry("regression",certificate)}
            val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {init(keys)}
            val tls=SSLContext.getInstance("TLS").apply {init(null,trust.trustManagers,null)}
            listOf("json","xml","html","svg","image","form","multipart","ndjson","events","charset").forEach {type ->
                val c=java.net.URL("https://127.0.0.1:18443/$type").openConnection() as HttpsURLConnection
                try {
                    c.sslSocketFactory=tls.socketFactory;c.connectTimeout=5000;c.readTimeout=5000
                    c.setRequestProperty("Connection","close")
                    results.put(JSONObject().put("path","/$type").put("status",c.responseCode).put("bytes",c.inputStream.use {it.readBytes().size}))
                } finally {c.disconnect()}
            }
            report.put("ok",true)
        } catch(e: Exception) {report.put("ok",false);report.put("error",e.toString())}
        File(context.filesDir,"preview-regression.json").writeText(report.toString(2))
    }
}
