package com.tictube

import android.accounts.Account
import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AuthManager private constructor(private val context: Context) {

    companion object {
        private const val TAG = "AuthManager"
        const val YOUTUBE_READONLY_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
        const val SCOPE = "oauth2:$YOUTUBE_READONLY_SCOPE"
        private const val TOKEN_CACHE_TTL_MS = 40L * 60L * 1000L // 40 minutes

        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: AuthManager? = null

        fun getInstance(ctx: Context): AuthManager =
            instance ?: synchronized(this) {
                instance ?: AuthManager(ctx.applicationContext).also { instance = it }
            }
    }

    private val settings = SettingsManager.getInstance(context)
    private val tokenMutex = Mutex()

    @Volatile
    private var cachedToken: String? = null

    @Volatile
    private var cachedTokenAccount: String = ""

    @Volatile
    private var cachedTokenAtMs: Long = 0L

    @Volatile
    var lastError: String? = null
        private set

    suspend fun getAccessToken(forceRefresh: Boolean = false): String? = withContext(Dispatchers.IO) {
        tokenMutex.withLock {
            lastError = null
            val account = resolveAccount() ?: run {
                clearMemoryCacheLocked()
                return@withLock null
            }

            val now = System.currentTimeMillis()
            if (!forceRefresh &&
                cachedToken != null &&
                cachedTokenAccount == account.name &&
                now - cachedTokenAtMs < TOKEN_CACHE_TTL_MS
            ) {
                return@withLock cachedToken
            }

            try {
                var token = GoogleAuthUtil.getToken(context, account, SCOPE)
                if (forceRefresh) {
                    GoogleAuthUtil.clearToken(context, token)
                    token = GoogleAuthUtil.getToken(context, account, SCOPE)
                }
                cachedToken = token
                cachedTokenAccount = account.name
                cachedTokenAtMs = System.currentTimeMillis()
                return@withLock token
            } catch (e: CancellationException) {
                throw e
            } catch (e: UserRecoverableAuthException) {
                clearMemoryCacheLocked()
                lastError = "YouTube permission needs reconnect"
                Log.w(TAG, "User action required for YouTube token", e)
            } catch (e: Exception) {
                clearMemoryCacheLocked()
                lastError = e.localizedMessage ?: "Could not get Google token"
                Log.w(TAG, "Could not get Google token", e)
            }
            return@withLock null
        }
    }

    suspend fun invalidateToken(token: String) = withContext(Dispatchers.IO) {
        tokenMutex.withLock {
            clearMemoryCacheLocked()
            try {
                GoogleAuthUtil.clearToken(context, token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not clear cached Google token", e)
            }
        }
    }

    fun clearMemoryCache() {
        clearMemoryCacheLocked()
    }

    private fun clearMemoryCacheLocked() {
        cachedToken = null
        cachedTokenAccount = ""
        cachedTokenAtMs = 0L
    }

    private fun resolveAccount(): Account? {
        val signedIn = GoogleSignIn.getLastSignedInAccount(context)
        if (signedIn != null && !GoogleSignIn.hasPermissions(signedIn, Scope(YOUTUBE_READONLY_SCOPE))) {
            lastError = "YouTube permission is not granted"
            return null
        }

        signedIn?.account?.let { return it }
        val email = signedIn?.email?.takeIf { it.isNotBlank() } ?: settings.accountName
        return email.takeIf { it.isNotBlank() }?.let { Account(it, "com.google") }
    }
}
