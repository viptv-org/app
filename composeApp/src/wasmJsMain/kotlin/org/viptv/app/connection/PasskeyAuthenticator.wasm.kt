package org.viptv.app.connection

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@JsFun("""() => typeof window !== 'undefined' && typeof window.PublicKeyCredential === 'function'
  && !!navigator.credentials && typeof navigator.credentials.create === 'function'""")
private external fun webAuthnPresent(): Boolean

@JsFun("""(answered) => {
  try {
    const check = window.PublicKeyCredential && window.PublicKeyCredential.isConditionalMediationAvailable;
    if (typeof check !== 'function') { answered(false); return; }
    check.call(window.PublicKeyCredential).then(value => answered(!!value), () => answered(false));
  } catch (error) { answered(false); }
}""")
private external fun webAuthnConditional(answered: (Boolean) -> Unit)

@JsFun("""(mode, optionsJson, conditional, answered, failed) => {
  const fromB64 = value => {
    const text = String(value).replace(/-/g, '+').replace(/_/g, '/');
    const padded = text + '='.repeat((4 - text.length % 4) % 4);
    const binary = atob(padded);
    const bytes = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes.buffer;
  };
  const toB64 = buffer => {
    if (buffer === null || buffer === undefined) return null;
    const bytes = new Uint8Array(buffer);
    let binary = '';
    for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
    return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  };
  const fail = error => {
    const name = error && error.name;
    failed(name === 'NotAllowedError' || name === 'AbortError' ? 'cancelled' : name === 'InvalidStateError' ? 'exists' : 'failed');
  };
  try {
    const options = JSON.parse(optionsJson);
    options.challenge = fromB64(options.challenge);
    if (options.user && options.user.id) options.user.id = fromB64(options.user.id);
    for (const list of [options.excludeCredentials, options.allowCredentials]) {
      if (Array.isArray(list)) for (const entry of list) entry.id = fromB64(entry.id);
    }
    if (globalThis.__viptvPasskeyAbort) { globalThis.__viptvPasskeyAbort.abort(); }
    const abort = new AbortController();
    globalThis.__viptvPasskeyAbort = abort;
    const request = mode === 'create'
      ? navigator.credentials.create({ publicKey: options, signal: abort.signal })
      : navigator.credentials.get(Object.assign({ publicKey: options, signal: abort.signal }, conditional ? { mediation: 'conditional' } : {}));
    request.then(credential => {
      if (globalThis.__viptvPasskeyAbort === abort) globalThis.__viptvPasskeyAbort = null;
      if (!credential) { failed('cancelled'); return; }
      const response = credential.response;
      const body = { clientDataJSON: toB64(response.clientDataJSON) };
      if (mode === 'create') {
        body.attestationObject = toB64(response.attestationObject);
        if (typeof response.getTransports === 'function') body.transports = response.getTransports();
      } else {
        body.authenticatorData = toB64(response.authenticatorData);
        body.signature = toB64(response.signature);
        body.userHandle = toB64(response.userHandle);
      }
      let extensions = {};
      try { extensions = credential.getClientExtensionResults() || {}; } catch (ignored) {}
      answered(JSON.stringify({ id: credential.id, rawId: toB64(credential.rawId), type: credential.type, response: body, extensions }));
    }, error => {
      if (globalThis.__viptvPasskeyAbort === abort) globalThis.__viptvPasskeyAbort = null;
      fail(error);
    });
  } catch (error) { fail(error); }
}""")
private external fun webAuthnCeremony(mode: String, optionsJson: String, conditional: Boolean, answered: (String) -> Unit, failed: (String) -> Unit)

@JsFun("""() => { if (globalThis.__viptvPasskeyAbort) { globalThis.__viptvPasskeyAbort.abort(); globalThis.__viptvPasskeyAbort = null; } }""")
private external fun webAuthnAbort()

@JsFun("""() => {
  const agent = navigator.userAgent || '';
  const browser = /Edg\//.test(agent) ? 'Edge' : /OPR\//.test(agent) ? 'Opera' : /Firefox\//.test(agent) ? 'Firefox'
    : /Chrome\//.test(agent) ? 'Chrome' : /Safari\//.test(agent) ? 'Safari' : '';
  const os = /iPhone|iPad|iPod/.test(agent) ? 'iOS' : /Android/.test(agent) ? 'Android' : /Mac OS X/.test(agent) ? 'macOS'
    : /Windows/.test(agent) ? 'Windows' : /CrOS/.test(agent) ? 'ChromeOS' : /Linux/.test(agent) ? 'Linux' : '';
  return (browser || 'Passkey') + ' on ' + (os || 'Passkey');
}""")
private external fun webAuthnDeviceName(): String

private object BrowserPasskeyAuthenticator : PasskeyAuthenticator {
    override val available: Boolean get() = try { webAuthnPresent() } catch (_: Throwable) { false }

    override suspend fun create(publicKey: JsonObject): JsonObject = ceremony("create", publicKey, false)

    override suspend fun get(publicKey: JsonObject, conditional: Boolean): JsonObject = ceremony("get", publicKey, conditional)

    override suspend fun conditionalAvailable(): Boolean = available && suspendCancellableCoroutine { continuation ->
        webAuthnConditional { value -> if (continuation.isActive) continuation.resume(value) }
    }

    override fun cancelPending() = webAuthnAbort()

    override fun suggestedName(): String = webAuthnDeviceName()

    private suspend fun ceremony(mode: String, publicKey: JsonObject, conditional: Boolean): JsonObject {
        if (!available) throw PasskeyFailed()
        val raw = suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { webAuthnAbort() }
            webAuthnCeremony(mode, publicKey.toString(), conditional,
                { value -> if (continuation.isActive) continuation.resume(value) },
                { reason ->
                    if (continuation.isActive) continuation.resumeWithException(when (reason) {
                        "cancelled" -> PasskeyCancelled()
                        "exists" -> PasskeyAlreadyOnDevice()
                        else -> PasskeyFailed()
                    })
                })
        }
        return Json.parseToJsonElement(raw).jsonObject
    }
}

internal actual fun platformPasskeyAuthenticator(): PasskeyAuthenticator = BrowserPasskeyAuthenticator
