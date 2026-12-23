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
private const val JOB_REPEAT = 2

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
        connectTimeout = 8000
        readTimeout = 8000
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
    if (!prefs(context).getBoolean("on", false)) {
        jobs.cancelAll()
        return
    }
    val portal = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        .build()
    connectivity.registerNetworkCallback(portal, wake)
    // Backstop for when the 24 hour account runs out while still connected.
    jobs.schedule(
        JobInfo.Builder(JOB_REPEAT, ComponentName(context, LoginJob::class.java))
            .setPeriodic(15 * 60 * 1000L).setPersisted(true).build()
    )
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
    var result: Result = Result.Failed("Could not reach the portal")
    var reached = false
    for (attempt in 1..3) {
        try {
            open(network, "$HOST/").inputStream.use { it.readBytes() }
            reached = true
            result = Portal { body -> post(network, body) }.login(details, savedAccount(context))
            break
        } catch (e: Exception) {
            result = Result.Failed("Could not reach the portal (${e.javaClass.simpleName})")
            Thread.sleep(2000)
        }
    }
    val words = when (val r = result) {
        is Result.LoggedIn -> {
            prefs(context).edit().putString("login", r.account.login)
                .putString("password", r.account.password).apply()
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

private fun savedAccount(context: Context): Account? = prefs(context).run {
    val login = getString("login", null) ?: return null
    Account(login, getString("password", "")!!)
}

private fun post(network: Network, body: String): String {
    val connection = open(network, "$HOST/portal_api.php")
    connection.requestMethod = "POST"
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
    connection.setRequestProperty("Accept", "application/json")
    connection.setRequestProperty("X-Requested-With", "XMLHttpRequest")
    connection.setRequestProperty("Referer", "$HOST/101/portal/")
    connection.outputStream.use { it.write(body.toByteArray()) }
    return connection.inputStream.bufferedReader().use { it.readText() }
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
            .setContentIntent(show).setAutoCancel(true).build(),
    )
}
