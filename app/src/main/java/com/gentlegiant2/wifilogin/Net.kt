package com.gentlegiant2.wifilogin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.webkit.WebSettings
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

const val HOST = "https://controller.access.network"
private const val JOB_NOW = 1

fun prefs(context: Context) = context.getSharedPreferences("app", Context.MODE_PRIVATE)

fun details(context: Context) = prefs(context).run {
    Details(
        getString("last", "")!!, getString("first", "")!!, getString("email", "")!!,
        getString("prefix", "")!!, getString("phone", "")!!, getString("company", "")!!,
    )
}

fun wifiNetworks(context: Context): List<Network> {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    @Suppress("DEPRECATION")
    return connectivity.allNetworks.filter {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}

fun open(network: Network, address: String) =
    (network.openConnection(URL(address)) as HttpURLConnection).apply {
        connectTimeout = 15000
        readTimeout = 30000
    }

/** Turns the automatic login on or off to match the saved switch. */
fun arm(context: Context) {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val jobs = context.getSystemService(JobScheduler::class.java)
    // Android adds the network to this intent, so it has to be mutable.
    val wake = PendingIntent.getBroadcast(
        context, 0, Intent(context, Wake::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
    runCatching { connectivity.unregisterNetworkCallback(wake) }
    jobs.cancel(2) // The repeating check from version 0.2.
    if (!prefs(context).getBoolean("on", false)) {
        jobs.cancelAll()
        return
    }
    val portal = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        .build()
    connectivity.registerNetworkCallback(portal, wake)
}

/** Android calls this when a Wi-Fi with a sign-in page appears, and after a restart or update. */
class Wake : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != null) return arm(context)
        context.getSystemService(JobScheduler::class.java).schedule(
            JobInfo.Builder(JOB_NOW, ComponentName(context, LoginJob::class.java))
                .setExpedited(true).build()
        )
    }
}

class LoginJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        thread {
            runCatching { logIn(applicationContext) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

private val lock = Any()

/** Logs in on the current Wi-Fi if it shows the Airbus portal. Returns what happened, in words. */
fun logIn(context: Context): String = synchronized(lock) {
    val details = details(context)
    if (!prefs(context).getBoolean("accepted", false) || !details.complete) {
        return "Fill in your details and accept the charter first."
    }
    val network = wifiNetworks(context).firstOrNull() ?: return "Not on Wi-Fi."
    CookieHandler.setDefault(CookieManager())
    var step = "page"
    var began = System.currentTimeMillis()
    var reached = false
    // Only opening the page is retried. Repeating a registration could make a second account.
    for (attempt in 1..3) {
        try {
            open(network, "$HOST/")
                .apply { setRequestProperty("User-Agent", WebSettings.getDefaultUserAgent(context)) }
                .inputStream.use { it.readBytes() }
            reached = true
            break
        } catch (e: Exception) {
            Thread.sleep(2000)
        }
    }
    val result = if (!reached) Result.Failed("Could not reach the portal") else try {
        val portal = Portal({ keep(context, it) }) { body ->
            step = body.substringAfter("action=").substringBefore('&')
            began = System.currentTimeMillis()
            post(network, body, WebSettings.getDefaultUserAgent(context))
        }
        portal.login(details, savedAccount(context))
    } catch (e: BadAnswer) {
        Result.Failed("Unexpected reply at '$step': ${e.reply}")
    } catch (e: Exception) {
        val seconds = (System.currentTimeMillis() - began) / 1000
        Result.Failed("Failed at '$step' after $seconds s (${e.javaClass.simpleName})")
    }
    val words = when (val r = result) {
        is Result.LoggedIn -> {
            keep(context, r.account)
            // Ask Android to check again, which clears its "Sign in to network" alert.
            context.getSystemService(ConnectivityManager::class.java).reportNetworkConnectivity(network, true)
            "Logged in."
        }
        Result.AlreadyIn -> "Already logged in."
        Result.NotOurPortal -> "This Wi-Fi is not the Airbus portal, so nothing was sent."
        is Result.Failed -> r.why + "."
    }
    // Other networks have no such portal: stay quiet when it cannot be reached at all.
    if (result is Result.Failed && reached) alert(context, words)
    val time = SimpleDateFormat("MMM d, HH:mm", Locale.US).format(Date())
    prefs(context).edit().putString("status", "$time: $words").apply()
    return words
}

private fun keep(context: Context, account: Account) =
    prefs(context).edit().putString("login", account.login).putString("password", account.password).apply()

private fun savedAccount(context: Context): Account? = prefs(context).run {
    val login = getString("login", null) ?: return null
    Account(login, getString("password", "")!!)
}

private fun post(network: Network, body: String, browser: String): String {
    val connection = open(network, "$HOST/portal_api.php")
    connection.requestMethod = "POST"
    connection.setRequestProperty("User-Agent", browser)
    connection.setRequestProperty("Origin", HOST)
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
    connection.setRequestProperty("Accept", "application/json")
    connection.setRequestProperty("X-Requested-With", "XMLHttpRequest")
    connection.setRequestProperty("Referer", "$HOST/101/portal/")
    connection.outputStream.use { it.write(body.toByteArray()) }
    val code = connection.responseCode
    val stream = if (code < 400) connection.inputStream else connection.errorStream
    val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    return if (code == 200) text else "HTTP $code ${connection.getHeaderField("Location").orEmpty()} $text"
}

private fun alert(context: Context, words: String) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel("failed", "Login failed", NotificationManager.IMPORTANCE_DEFAULT)
    )
    val show = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )
    manager.notify(
        1,
        Notification.Builder(context, "failed").setSmallIcon(R.drawable.icon)
            .setContentTitle("Wi-Fi login failed").setContentText(words)
            .setStyle(Notification.BigTextStyle().bigText(words))
            .setContentIntent(show).setAutoCancel(true).build(),
    )
}
