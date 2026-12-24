package org.viptv.app.state

import kotlinx.coroutines.CancellationException

internal fun signInOnly(held: HeldSession?, kidsLast: Boolean?): Boolean = held?.server?.restricted ?: (kidsLast == true)

internal val ApplicationController.signInOnly: Boolean get() = signInOnly(heldSession.value, kidsLast.value)

internal suspend fun ApplicationController.readKidsLast(savedSession: Boolean) {
    if (kidsLast.value != null) return
    val saved = try { sessionStore.kidsProfileLast() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { true }
    val known = saved ?: if (savedSession) readLastProfile()?.kids != false else false
    if (kidsLast.value != null) return
    if (saved == null && savedSession) saveKidsLast(known) else kidsLast.value = known
}

internal suspend fun ApplicationController.saveKidsLast(kids: Boolean) {
    if (kids) kidsLast.value = true
    try { sessionStore.saveKidsProfileLast(kids) } catch (error: CancellationException) { throw error } catch (_: Exception) { }
    kidsLast.value = kids
}
