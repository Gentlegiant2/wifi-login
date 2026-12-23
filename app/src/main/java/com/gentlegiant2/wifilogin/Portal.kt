package com.gentlegiant2.wifilogin

import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder

data class Details(
    val last: String, val first: String, val email: String,
    val prefix: String, val phone: String, val company: String,
) {
    val complete get() = listOf(last, first, email, company).all { it.isNotBlank() }
}

class BadAnswer(val reply: String) : Exception()

data class Account(val login: String, val password: String)

sealed class Result {
    object AlreadyIn : Result()
    object NotOurPortal : Result()
    data class LoggedIn(val account: Account) : Result()
    data class Failed(val why: String) : Result()
}

/** The portal's own requests, in the order its page sends them. [post] sends one form body. */
class Portal(
    private val registered: (Account) -> Unit = {},
    private val post: (String) -> String,
) {
    private fun send(vararg fields: Pair<String, String>): JSONObject {
        val answer = post(fields.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" })
        return try {
            JSONObject(answer.trim().removePrefix("\uFEFF"))
        } catch (e: JSONException) {
            val start = answer.replace(Regex("\\s+"), " ").trim().take(300)
            throw BadAnswer(if (start.isEmpty()) "an empty reply" else start)
        }
    }

    fun login(details: Details, saved: Account?): Result {
        val start = send("action" to "init", "free_urls" to "")
        if (start.optString("step") == "FEEDBACK") return Result.AlreadyIn
        // Many places use this same portal software; only ever register on the Airbus one.
        val policy = start.optJSONObject("logon")?.optJSONObject("policy")?.toString().orEmpty()
        if (!policy.contains("AIRBUS", ignoreCase = true)) return Result.NotOurPortal

        if (saved != null && authenticate(saved)) return Result.LoggedIn(saved)

        val answer = send(
            "action" to "subscribe", "type" to "direct",
            "user_login" to "", "user_password" to "", "user_password_confirm" to "",
            "last_name" to details.last, "first_name" to details.first,
            "email_address" to details.email, "prefix" to details.prefix, "phone" to details.phone,
            "private_policy_accept" to "false", "organizational_unit_name" to details.company,
            "gender" to "", "interests" to "",
        )
        val made = answer.optJSONObject("info")?.optJSONObject("subscribe")
        val login = made?.optString("login").orEmpty()
        val password = made?.optString("password").orEmpty()
        if (login.isEmpty() || password.isEmpty()) return Result.Failed("Registration refused" + reason(answer))
        val account = Account(login, password)
        // Kept at once, so a failed login later does not register a second time.
        registered(account)
        return if (authenticate(account)) Result.LoggedIn(account) else Result.Failed("Login refused")
    }

    private fun authenticate(account: Account) = send(
        "action" to "authenticate", "login" to account.login, "password" to account.password,
        "policy_accept" to "true", "private_policy_accept" to "false",
        "from_ajax" to "true", "wispr_mode" to "false",
    ).optString("step") == "FEEDBACK"

    private fun reason(answer: JSONObject): String {
        val code = answer.optJSONObject("error")?.optString("code")
            ?: answer.optJSONObject("info")?.optString("code")
        return if (code.isNullOrEmpty()) "" else " ($code)"
    }
}
