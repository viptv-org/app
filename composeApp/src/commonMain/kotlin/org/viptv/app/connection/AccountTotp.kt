package org.viptv.app.connection

import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class SignInCodeRequired(val challengeToken: String) : Exception("Enter your code")

internal fun signInChallenge(failure: RemoteFailure): SignInCodeRequired? {
    if (failure.status != 401 || failure.code != "totp_required") return null
    val token = failure.body?.let { body ->
        try { Json.parseToJsonElement(body).jsonObject["challenge_token"]?.jsonPrimitive?.contentOrNull }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
    } ?: return null
    return SignInCodeRequired(token)
}

internal const val CODE_INCORRECT = "That code is not correct. Try again."
internal const val CODE_RATE_LIMITED = "Too many attempts. Wait a minute and try again."

internal class SignInCodeFailure(val message: String, val ended: Boolean)

internal fun signInCodeFailure(error: Throwable): SignInCodeFailure {
    val failure = error as? RemoteFailure
    return when {
        failure?.code == "totp_attempts_exhausted" -> SignInCodeFailure("Too many incorrect codes. Sign in again.", true)
        failure?.status == 410 || failure?.code == "challenge_expired" ->
            SignInCodeFailure("This sign-in timed out. Enter your password again.", true)
        failure?.status == 429 -> SignInCodeFailure(CODE_RATE_LIMITED, false)
        failure?.code == "totp_incorrect" -> SignInCodeFailure(CODE_INCORRECT, false)
        else -> SignInCodeFailure("Could not check your code. Try again.", false)
    }
}

internal class TotpSetup(val secret: String, val uri: String)

internal class StepUpCodeRequired : Exception("Enter your code")

internal suspend fun RemoteConnection.totpEnabled(): Boolean? = try {
    call("/api/auth/totp").jsonObject["enabled"]?.jsonPrimitive?.booleanOrNull ?: false
} catch (failure: RemoteFailure) {
    if (failure.status == 404) null else throw failure
}

internal suspend fun RemoteConnection.stepUp(password: String, code: String?) {
    try {
        credentialCall("/api/auth/step-up", buildJsonObject {
            put("password", password)
            code?.let { put("code", it) }
        })
    } catch (failure: RemoteFailure) {
        if (failure.code == "totp_required" && code == null) throw StepUpCodeRequired()
        throw failure
    }
}

internal suspend fun RemoteConnection.startTotpSetup(): TotpSetup {
    val value = call("/api/auth/totp/setup", HttpMethod.Post, buildJsonObject { }).jsonObject
    val secret = value["secret_base32"]?.jsonPrimitive?.contentOrNull
    val uri = value["otpauth_uri"]?.jsonPrimitive?.contentOrNull
    if (secret.isNullOrBlank() || uri.isNullOrBlank()) throw RemoteFailure(502, "The server did not provide a setup key.")
    return TotpSetup(secret, uri)
}

internal suspend fun RemoteConnection.verifyTotp(code: String) {
    call("/api/auth/totp/verify", HttpMethod.Post, buildJsonObject { put("code", code) })
}

internal suspend fun RemoteConnection.disableTotp() {
    call("/api/auth/totp", HttpMethod.Delete)
}
