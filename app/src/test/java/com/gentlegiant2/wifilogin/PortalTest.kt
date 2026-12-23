package com.gentlegiant2.wifilogin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalTest {
    private val details = Details("Doe", "Jane", "jane@example.com", "", "", "Example")
    private val start = """{"step":"LOGON","logon":{"policy":{"en":{"text":"Wifi Guest Charter AIRBUS Atlantic"}}}}"""

    private fun portal(sent: MutableList<String>, vararg answers: String) =
        Portal(post = { body -> sent.add(body); answers[sent.size - 1] })

    @Test fun registersThenLogsIn() {
        val sent = mutableListOf<String>()
        val result = portal(sent, start, """{"info":{"subscribe":{"login":"ab","password":"cd"}}}""", """{"step":"FEEDBACK"}""")
            .login(details, null)
        assertEquals(Result.LoggedIn(Account("ab", "cd")), result)
        assertTrue(sent[1].contains("email_address=jane%40example.com"))
        assertTrue(sent[2].startsWith("action=authenticate&login=ab&password=cd&policy_accept=true"))
    }

    @Test fun reusesAWorkingAccount() {
        val sent = mutableListOf<String>()
        portal(sent, start, """{"step":"FEEDBACK"}""").login(details, Account("ab", "cd"))
        assertEquals(2, sent.size)
    }

    @Test fun sendsNothingToAnotherPortal() {
        val sent = mutableListOf<String>()
        val result = portal(sent, """{"step":"LOGON","logon":{"policy":{"en":{"text":"Hotel"}}}}""").login(details, null)
        assertEquals(Result.NotOurPortal, result)
        assertEquals(1, sent.size)
    }
}
