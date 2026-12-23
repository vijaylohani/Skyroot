package com.example.ai

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import com.example.BuildConfig
import com.example.R
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val MIRROR_PREFS = "skyroot_appcheck_mirror"
private const val MIRROR_VERIFIED_TOKEN = "verified_debug_token"

object AppCheckDiagnostics {
    @Volatile
    var lastStatus: String = "Not initialized"
        private set

    @Volatile
    var hasVerifiedDebugToken: Boolean = false
        private set

    internal fun update(status: String, verified: Boolean = hasVerifiedDebugToken) {
        lastStatus = status
        hasVerifiedDebugToken = verified
    }
}

@SuppressLint("ApplySharedPref")
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()
            val persistenceKey = FirebaseApp.getInstance().persistenceKey
            val sdkPrefs = context.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            val mirrorPrefs = context.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)

            if (!debugToken.isNullOrEmpty()) {
                // Synchronous commit=true ensures the debug token is persisted before DebugAppCheckProviderFactory initializes.
                sdkPrefs.edit(commit = true) { putString(DEBUG_SECRET_KEY, debugToken) }
                mirrorPrefs.edit(commit = true) { putString(MIRROR_VERIFIED_TOKEN, debugToken) }
                Log.d(TAG, "App Check debug secret configured from launch intent.")
                AppCheckDiagnostics.update("Debug token active (launch intent)", verified = true)
            } else {
                val mirrored = mirrorPrefs.getString(MIRROR_VERIFIED_TOKEN, null)
                if (!mirrored.isNullOrEmpty()) {
                    sdkPrefs.edit(commit = true) { putString(DEBUG_SECRET_KEY, mirrored) }
                    Log.d(TAG, "Restored verified App Check debug token from cache.")
                    AppCheckDiagnostics.update("Debug token active (cached)", verified = true)
                } else {
                    Log.i(TAG, "No FIREBASE_APPCHECK_DEBUG_TOKEN in launch intent or verified cache.")
                    AppCheckDiagnostics.update(
                        "No FIREBASE_APPCHECK_DEBUG_TOKEN in intent (relaunch preview, paste debug token in Engine, or use Groq/Termux)",
                        verified = false
                    )
                }
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val siteKey = runCatching { context.getString(R.string.recaptcha_site_key) }.getOrDefault("")
            if (siteKey.isNotBlank()) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                AppCheckDiagnostics.update("Release reCAPTCHA App Check configured", verified = true)
            } else {
                Log.e(TAG, "recaptcha_site_key resource string is blank.")
                AppCheckDiagnostics.update("recaptcha_site_key is blank", verified = false)
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
        AppCheckDiagnostics.update("App Check init error: ${e.message}", verified = false)
    }
}

@SuppressLint("ApplySharedPref")
fun applyManualDebugToken(context: Context, rawToken: String): Boolean {
    if (!BuildConfig.DEBUG) return false
    val clean = rawToken.trim()
    if (clean.isEmpty()) return false
    return runCatching {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        context.getSharedPreferences("$DEBUG_STORE_PREFIX$persistenceKey", Context.MODE_PRIVATE)
            .edit(commit = true) { putString(DEBUG_SECRET_KEY, clean) }
        context.getSharedPreferences(MIRROR_PREFS, Context.MODE_PRIVATE)
            .edit(commit = true) { putString(MIRROR_VERIFIED_TOKEN, clean) }
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            DebugAppCheckProviderFactory.getInstance()
        )
        AppCheckDiagnostics.update("Debug token active (custom)", verified = true)
        true
    }.getOrDefault(false)
}

