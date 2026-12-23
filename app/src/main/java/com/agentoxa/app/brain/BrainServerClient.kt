package com.agentoxa.app.brain

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Failure talking to the brain server, with a Bengali message for the UI. */
class BrainServerException(
    messageBn: String,
    val httpCode: Int = 0
) : IOException(messageBn)

/**
 * Talks to Mr Dulal's brain server. Pairing code goes in once at
 * register; after that only the device tokens are used, stored encrypted
 * by [BrainSettingsStore]. A 401 triggers exactly one refresh and one
 * retry. Nothing here can click, type or open apps — think returns an
 * intent for the living figure, and that is all.
 */
class BrainServerClient(context: Context) {

    private val appContext = context.applicationContext
    private val authMutex = Mutex()

    /**
     * Pair this phone: POST /v1/devices/register with the code Mr Dulal
     * typed. Saves tokens encrypted on success.
     */
    suspend fun register(baseUrl: String, pairingCode: String): BrainTokens =
        authMutex.withLock {
            val base = BrainProtocol.normalizeBaseUrl(baseUrl)
                ?: throw BrainServerException(
                    "সার্ভারের ঠিকানাটা ঠিক মনে হচ্ছে না। https:// দিয়ে পুরো ঠিকানা দিন।"
                )
            if (pairingCode.isBlank()) {
                throw BrainServerException("জোড়া দেওয়ার কোডটা লিখুন।")
            }
            val deviceName = "Agent Oxa (${Build.MODEL ?: "phone"})"
            val (code, body) = postJson(
                BrainProtocol.endpointUrl(base, "/v1/devices/register"),
                BrainProtocol.buildRegisterJson(pairingCode.trim(), deviceName),
                bearerToken = null,
                readTimeoutMs = 30_000
            )
            when (code) {
                in 200..299 -> Unit
                403 -> throw BrainServerException(
                    "জোড়া দেওয়ার কোড মেলেনি। সার্ভারের PAIRING_CODE আবার দেখুন।", code
                )
                429 -> throw BrainServerException(
                    "অনেকবার চেষ্টা হয়েছে। একটু পরে আবার জোড়া দিন।", code
                )
                else -> throw BrainServerException(
                    "সার্ভার জোড়া দিতে রাজি হয়নি (HTTP $code)।", code
                )
            }
            val tokens = BrainProtocol.parseTokens(body)
                ?: throw BrainServerException("সার্ভারের উত্তর বোঝা যায়নি।")
            BrainSettingsStore.saveTokens(appContext, tokens)
            BrainLinkStatus.paired.value = true
            BrainLinkStatus.statusBn.value =
                "সার্ভার মস্তিষ্ক: জোড়া দেওয়া হয়েছে (ডিভাইস ${tokens.deviceId.take(8)})।"
            tokens
        }

    /**
     * Unpair: ask the server to revoke this device (best effort), then
     * forget tokens and pairing code on the phone either way.
     * Returns true if the server confirmed the revoke.
     */
    suspend fun unpair(): Boolean = authMutex.withLock {
        val settings = BrainSettingsStore.load(appContext)
        var revoked = false
        if (settings.isPaired && settings.accessToken.isNotBlank()) {
            revoked = try {
                val (code, _) = postJson(
                    BrainProtocol.endpointUrl(settings.baseUrl, "/v1/devices/revoke"),
                    "{}",
                    bearerToken = settings.accessToken,
                    readTimeoutMs = 15_000
                )
                code in 200..299
            } catch (e: Exception) {
                false
            }
        }
        BrainSettingsStore.clearPairing(appContext)
        BrainLinkStatus.paired.value = false
        BrainLinkStatus.statusBn.value = if (revoked) {
            "সার্ভার মস্তিষ্ক: জোড়া খুলে দেওয়া হয়েছে, সার্ভারেও বাতিল হয়েছে।"
        } else {
            "সার্ভার মস্তিষ্ক: এই ফোন থেকে জোড়া খুলে দেওয়া হয়েছে।"
        }
        revoked
    }

    /**
     * One think round-trip: POST /v1/brain/think. Refreshes the access
     * token first if it is locally expired, and once more on a 401.
     * Throws [BrainServerException] on any failure; the caller backs off
     * and the local reflex brain keeps the figure alive meanwhile.
     */
    suspend fun think(situation: SituationSnapshot): BrainIntent {
        var settings = BrainSettingsStore.load(appContext)
        if (!settings.isPaired) {
            throw BrainServerException("সার্ভার মস্তিষ্কে এখনো জোড়া দেওয়া হয়নি।")
        }
        if (settings.accessToken.isBlank() ||
            System.currentTimeMillis() >= settings.accessExpiresAtMs
        ) {
            refreshTokens(staleAccessToken = null)
            settings = BrainSettingsStore.load(appContext)
        }
        val body = BrainProtocol.buildSituationJson(situation)
        var (code, response) = postJson(
            BrainProtocol.endpointUrl(settings.baseUrl, "/v1/brain/think"),
            body,
            bearerToken = settings.accessToken,
            readTimeoutMs = 25_000
        )
        if (code == 401) {
            // Exactly one refresh, exactly one retry.
            refreshTokens(staleAccessToken = settings.accessToken)
            val refreshed = BrainSettingsStore.load(appContext)
            val retry = postJson(
                BrainProtocol.endpointUrl(refreshed.baseUrl, "/v1/brain/think"),
                body,
                bearerToken = refreshed.accessToken,
                readTimeoutMs = 25_000
            )
            code = retry.first
            response = retry.second
        }
        if (code !in 200..299) {
            throw BrainServerException(
                when (code) {
                    401 -> "সার্ভার এই ফোনকে আর চিনছে না। আবার জোড়া দিন।"
                    429 -> "সার্ভার এখন ব্যস্ত। নিজের বুদ্ধিতে চলছে।"
                    else -> "সার্ভার মস্তিষ্ক উত্তর দেয়নি (HTTP $code)।"
                },
                code
            )
        }
        return BrainProtocol.parseIntent(response)
            ?: throw BrainServerException("সার্ভারের ভাবনা বোঝা যায়নি।")
    }

    /** POST /v1/auth/refresh; clears the pairing if the server refuses. */
    private suspend fun refreshTokens(staleAccessToken: String?) {
        authMutex.withLock {
            val settings = BrainSettingsStore.load(appContext)
            // Another caller may have refreshed while we waited: only
            // skip if the stored token is fresh AND is not the one the
            // server just rejected with 401.
            if (settings.accessToken.isNotBlank() &&
                settings.accessToken != staleAccessToken &&
                System.currentTimeMillis() < settings.accessExpiresAtMs
            ) {
                return
            }
            if (settings.baseUrl.isBlank() || settings.refreshToken.isBlank()) {
                throw BrainServerException("সার্ভার মস্তিষ্কে এখনো জোড়া দেওয়া হয়নি।")
            }
            val (code, body) = postJson(
                BrainProtocol.endpointUrl(settings.baseUrl, "/v1/auth/refresh"),
                BrainProtocol.buildRefreshJson(settings.refreshToken),
                bearerToken = null,
                readTimeoutMs = 20_000
            )
            if (code !in 200..299) {
                if (code == 401) {
                    // Refresh token dead/revoked: pairing is over, say so.
                    BrainSettingsStore.clearPairing(appContext)
                    BrainLinkStatus.paired.value = false
                    BrainLinkStatus.statusBn.value =
                        "সার্ভার মস্তিষ্ক: জোড়া বাতিল হয়ে গেছে। আবার জোড়া দিন।"
                }
                throw BrainServerException(
                    "সার্ভারের সঙ্গে নতুন করে পরিচয় হয়নি (HTTP $code)।", code
                )
            }
            val tokens = BrainProtocol.parseTokens(body)
                ?: throw BrainServerException("সার্ভারের উত্তর বোঝা যায়নি।")
            BrainSettingsStore.saveTokens(appContext, tokens)
        }
    }

    private suspend fun postJson(
        url: String,
        jsonBody: String,
        bearerToken: String?,
        readTimeoutMs: Int
    ): Pair<Int, String> = withContext(Dispatchers.IO) {
        val connection = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                if (!bearerToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
            }
        } catch (e: Exception) {
            throw BrainServerException("সার্ভারের ঠিকানায় পৌঁছানো যায়নি।")
        }
        try {
            connection.outputStream.use {
                it.write(jsonBody.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream
            else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                .orEmpty()
            code to body
        } catch (e: BrainServerException) {
            throw e
        } catch (e: Exception) {
            // Network down / server asleep / cleartext blocked: one calm
            // Bengali line, no exception text, no secrets.
            throw BrainServerException(
                "সার্ভার মস্তিষ্কে পৌঁছানো যাচ্ছে না। নিজের বুদ্ধিতে চলছে।"
            )
        } finally {
            connection.disconnect()
        }
    }
}
