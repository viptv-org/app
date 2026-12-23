package org.viptv.app.connection

class TypedPassword(val username: String, val password: String)

interface PasswordSaver {
    // Called before the form leaves the screen: the system reads the accepted values from its fields.
    fun accepted(typed: TypedPassword, formOpen: Boolean)
}

object NoPasswordSaver : PasswordSaver {
    override fun accepted(typed: TypedPassword, formOpen: Boolean) = Unit
}

internal expect fun platformPasswordSaver(): PasswordSaver
