package com.chessbook.app.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.chessbook.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Who is using the app: a guest, or a person who logged in with an email code. */
object Account {
    /** Returned by [sendCode]; needed again to check the code. */
    data class Code(val id: String, val ticket: String)

    var email by mutableStateOf<String?>(null)
        private set
    var guest by mutableStateOf(false)
        private set
    val entered: Boolean get() = guest || email != null

    // Same file Payments.kt uses, so purchases follow the logged-in account.
    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences("chessbook_auth", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        email = prefs(ctx).getString("email", null)
        guest = prefs(ctx).getBoolean("guest", false)
    }

    fun continueAsGuest(ctx: Context) {
        prefs(ctx).edit().putBoolean("guest", true).apply()
        guest = true
    }

    /** Leaves guest mode or logs out, and shows the login page again. */
    fun leave(ctx: Context) {
        val edit = prefs(ctx).edit().remove("guest").remove("email")
        // A guest keeps the anonymous session, so a guest purchase is not lost.
        if (email != null) {
            edit.remove("refresh")
            AppSettings.setPremiumFromServer(false)
            Payments.clear()
        }
        edit.apply()
        email = null
        guest = false
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        if (BuildConfig.SUPABASE_URL.isBlank()) error("Login is not set up in this build.")
        val c = URL(BuildConfig.SUPABASE_URL.trimEnd('/') + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000
            c.readTimeout = 25_000
            c.setRequestProperty("apikey", BuildConfig.SUPABASE_PUBLISHABLE_KEY)
            c.setRequestProperty("Content-Type", "application/json")
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (code !in 200..299) error(json.optString("error").ifBlank { "Server error ($code)" })
            return json
        } finally {
            c.disconnect()
        }
    }

    /** [previous] is set when resending. */
    suspend fun sendCode(address: String, previous: Code? = null): Result<Code> = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().put("action", if (previous == null) "send" else "resend").put("email", address)
            if (previous != null) body.put("verification_id", previous.id).put("ticket", previous.ticket)
            val j = post("/functions/v1/otp-auth", body)
            Code(j.getString("verification_id"), j.getString("ticket"))
        }
    }

    suspend fun verify(ctx: Context, address: String, code: Code, otp: String): Result<Unit> {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val body = JSONObject().put("action", "verify").put("email", address).put("otp", otp)
                    .put("verification_id", code.id).put("ticket", code.ticket)
                // If they used the app as a guest, let the server move any guest purchase.
                prefs(ctx).getString("refresh", null)?.let { old ->
                    runCatching {
                        val s = post("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", old))
                        prefs(ctx).edit().putString("refresh", s.getString("refresh_token")).apply()
                        body.put("guest_token", s.getString("access_token"))
                    }
                }
                post("/functions/v1/otp-auth", body).getString("refresh_token")
            }
        }
        return result.map { refresh ->
            prefs(ctx).edit().putString("refresh", refresh).apply()
        }
    }

    /** Called after the success animation, so the app opens behind the wave. */
    fun finishLogin(ctx: Context, address: String) {
        prefs(ctx).edit().putString("email", address).remove("guest").apply()
        guest = false
        email = address
        val app = ctx.applicationContext
        CoroutineScope(Dispatchers.Main).launch { Payments.refresh(app) }
    }
}
