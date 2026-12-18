package cl.ti3042.caracol

internal enum class LoginResult(val message: String) {
    SUCCESS(""),
    INVALID("Usuario o contraseña incorrectos."),
    LAST_ATTEMPT("Contraseña incorrecta. Te queda un intento antes de bloquear la cuenta."),
    RECOVERY_REQUIRED("Cuenta bloqueada. Solicita al administrador que la reactive. Si eres administrador, usa tu código de recuperación.")
}

internal data class LoginFailures(val count: Int = 0) {
    fun blocked(): LoginResult? = if (count >= 3) LoginResult.RECOVERY_REQUIRED else null
    fun afterFailure(): LoginFailures = LoginFailures((count + 1).coerceAtMost(3))
    fun failureResult(): LoginResult = blocked() ?: if (count == 2) LoginResult.LAST_ATTEMPT else LoginResult.INVALID
}
