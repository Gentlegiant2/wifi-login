package com.gentlegiant2.wifilogin

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val fields = LinkedHashMap<String, EditText>()
    private lateinit var accept: CheckBox
    private lateinit var auto: Switch
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val column = column()
        fun field(key: String, label: String, type: Int) {
            val input = EditText(this).apply {
                hint = label
                inputType = type
                setText(prefs(context).getString(key, ""))
            }
            fields[key] = input
            column.addView(input)
        }
        val name = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        column.addView(TextView(this).apply { text = "Your details, sent only to the portal"; textSize = 18f })
        field("last", "Last name", name)
        field("first", "First name", name)
        field("email", "Email address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        field("prefix", "Phone country code, e.g. 1 (optional)", InputType.TYPE_CLASS_NUMBER)
        field("phone", "Phone number (optional)", InputType.TYPE_CLASS_PHONE)
        field("company", "Company", name)

        column.addView(button("Read the charter (on the guest Wi-Fi)") { showCharter() })
        accept = CheckBox(this).apply {
            text = "I have read and accept the Wi-Fi Guest Charter. Accept it for me at each login."
            isChecked = prefs(context).getBoolean("accepted", false)
        }
        column.addView(accept)
        auto = Switch(this).apply {
            text = "Log in automatically"
            isChecked = prefs(context).getBoolean("on", false)
            setOnClickListener { save() }
        }
        column.addView(auto)
        status = TextView(this)
        column.addView(button("Save and log in now") {
            if (!save()) return@button
            status.text = "Logging in…"
            thread {
                val words = logIn(applicationContext)
                runOnUiThread { status.text = words }
            }
        })
        column.addView(status)
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(column) })
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    override fun onResume() {
        super.onResume()
        status.text = prefs(this).getString("status", "")
        arm(this)
    }

    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 48, 48, 48)
    }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun save(): Boolean {
        val edit = prefs(this).edit()
        val changed = fields.any { (key, input) -> prefs(this).getString(key, "") != input.text.toString().trim() }
        // A new name must not reuse the account registered under the old one.
        if (changed) edit.remove("login").remove("password")
        fields.forEach { (key, input) -> edit.putString(key, input.text.toString().trim()) }
        edit.putBoolean("accepted", accept.isChecked).apply()
        val ready = accept.isChecked && details(this).complete
        if (!ready) {
            auto.isChecked = false
            Toast.makeText(this, "Fill in name, email and company, and accept the charter.", Toast.LENGTH_LONG).show()
        }
        prefs(this).edit().putBoolean("on", auto.isChecked).apply()
        arm(this)
        return ready
    }

    override fun onPause() {
        super.onPause()
        if (accept.isChecked && details(this).complete || auto.isChecked) save()
    }

    /** Downloads the charter PDF from the portal and shows its pages. */
    private fun showCharter() {
        val network = wifiNetworks(this).firstOrNull()
        thread {
            val pages = runCatching {
                val address = "$HOST/portals/_policies/CharteGuest2019_en_CharteGuest2019_en_Charte%20Utilisateur-WIFI%20GUEST%20AA.pdf"
                val file = File(cacheDir, "charter.pdf")
                open(network!!, address).inputStream.use { from -> file.outputStream().use { from.copyTo(it) } }
                PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                    (0 until pdf.pageCount).map { n ->
                        pdf.openPage(n).use { page ->
                            val bitmap = Bitmap.createBitmap(1080, 1080 * page.height / page.width, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bitmap
                        }
                    }
                }
            }
            runOnUiThread {
                pages.onSuccess { list ->
                    val sheets = column().apply { setPadding(0, 0, 0, 0) }
                    list.forEach { sheets.addView(ImageView(this).apply { setImageBitmap(it); adjustViewBounds = true }) }
                    AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(sheets) })
                        .setPositiveButton("Close", null).show()
                }.onFailure {
                    Toast.makeText(this, "Join the guest Wi-Fi to read the charter.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
