package cl.ti3042.caracol

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.AtomicFile
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import org.json.JSONArray

class MainActivity : Activity() {
    private enum class Screen { CONNECTION, MONITOR, ACTUATOR }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(3)
    private val writes = Executors.newSingleThreadExecutor()
    private val feed = LiveFeed()
    private val ui by lazy { ScreenUi(this) }
    private val store by lazy { DataStore(applicationContext) }
    private val preferences by lazy { getSharedPreferences("connection", MODE_PRIVATE) }
    private var visible = false
    private var accountsKnown = false
    private var hasAccounts = false
    private var hasAdmin = false
    private var configuring = false
    private var administeringAccounts = false
    private var recovering = false
    private var recoveryCode: String? = null
    private var sessionUser = ""
    private var recoveryNoticeCount = 0
    private var busy = false
    private var desiredRole = Role.EDUCATOR
    private var role: Role? = null
    private var expiresAt = 0L
    private var screen = Screen.CONNECTION
    private var status = ""
    private val loginLocks = mutableMapOf<Role, LoginResult>()
    private var directorLockRevision = 0
    private val loginNames = mutableMapOf<Role, String>()
    private var directorLockAddress: String? = null
    private var refreshLoginControls: (() -> Unit)? = null

    private var server: MonitorServer? = null
    private var shareEpoch = 0
    private var shareBusy = false
    private var shareStatus = ""
    private var remote: RemoteMonitor? = null
    private var remoteToken: String? = null
    private var directorArchive: AtomicFile? = null
    private val historySyncLock = Any()
    private var nextHistorySync = 0L
    private var remoteSnapshot = Snapshot(null, false, null)
    private var remoteObservedAt = 0L
    private var nextPoll = 0L
    private var pollFailures = 0
    private var polling = false
    private var frozen: Snapshot? = null

    private var bluetooth: BluetoothIo? = null
    private var bluetoothEpoch = 0
    private var bluetoothTarget: BluetoothDevice? = null
    private var bluetoothFailures = 0
    private var bluetoothConnected = false
    private var bluetoothReady = false
    private var bluetoothStatus = "Desconectado"
    private var selectedDevice = ""
    private var selectedAction = Action.HIDE
    private var commandId = 0
    private var pending: Int? = null
    private var actionStatus = "Elige una acción y confirma el envío."

    private var simulation = false
    private var simulationValue = 348
    private var simulationHidden = false
    private var simulationSequence = 0L
    private var nextSample = 0L
    private var monitorValue: TextView? = null
    private var monitorDetail: TextView? = null
    private var monitorSource: TextView? = null
    private var monitorProgress: ProgressBar? = null
    private var connectionLabel: TextView? = null
    private var actionLabel: TextView? = null
    private var sendButton: Button? = null

    private val tick = object : Runnable {
        override fun run() {
            if (!visible) return
            val now = SystemClock.elapsedRealtime()
            if (role != null && now >= expiresAt) {
                signOut("La sesión venció. Ingresa de nuevo.")
            } else if (role?.canControlArduino == true && simulation && now >= nextSample) {
                sampleSimulation()
            } else if (role == Role.DIRECTOR && frozen == null && now >= nextPoll) {
                poll()
            }
            updateUi()
            refreshLoginControls?.invoke()
            main.postDelayed(this, 250)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        render()
        background({
            Triple(store.hasAccounts(), store.hasAdmin(),
                listOf(Role.EDUCATOR, Role.ADMIN).associateWith(store::loginStatus))
        }) { result ->
            accountsKnown = true
            result.onSuccess { (accounts, admin, locks) ->
                hasAccounts = accounts
                hasAdmin = admin
                locks.forEach { (account, lock) -> rememberLoginLock(account, lock) }
            }
            if (result.isFailure) status = "No se pudo abrir el almacenamiento local."
            render()
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        main.post(tick)
    }

    override fun onStop() {
        visible = false
        main.removeCallbacks(tick)
        if (role?.canControlArduino == true) {
            stopSource()
            stopShare()
            render()
        }
        super.onStop()
    }

    override fun onDestroy() {
        stopSource()
        stopShare()
        io.shutdown()
        writes.shutdown()
        super.onDestroy()
    }

    private fun render() {
        refreshLoginControls = null
        monitorValue = null
        monitorDetail = null
        monitorSource = null
        monitorProgress = null
        connectionLabel = null
        actionLabel = null
        sendButton = null
        if (recoveryCode != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val root = ui.column().apply { setBackgroundColor(ui.background) }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, keyboard.bottom))
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val body = ui.column(13).apply {
            setPadding(ui.dp(21), ui.dp(15), ui.dp(21), ui.dp(23))
        }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        if (role == null) {
            header(body, getString(R.string.app_name), "Monitoreo de ruido simulado en el aula")
            when {
                !accountsKnown -> ui.item(body, ui.label("Preparando almacenamiento…"))
                configuring -> setupForm(body)
                recovering -> recoveryForm(body)
                else -> loginForm(body)
            }
        } else if (role == Role.ADMIN && administeringAccounts) {
            header(body, "Administrar cuentas", Role.ADMIN.label)
            adminPanel(body)
            if (!busy) {
                ui.item(body, ui.button("Volver a Conexión") {
                    administeringAccounts = false
                    status = ""
                    render()
                })
                ui.item(body, ui.button("Cerrar sesión") { signOut("Sesión cerrada.") })
            }
        } else if (role == Role.EDUCATOR && recoveryCode != null) {
            header(body, "Crear administrador", "Configuración de cuentas")
            adminSetup(body)
        } else {
            val title = when (screen) {
                Screen.CONNECTION -> "Conexión"
                Screen.MONITOR -> "Monitoreo"
                Screen.ACTUATOR -> "Activador"
            }
            header(body, title, role!!.label + if (role == Role.DIRECTOR) " · Solo lectura" else "")
            when (screen) {
                Screen.CONNECTION -> connectionScreen(body)
                Screen.MONITOR -> monitorScreen(body)
                Screen.ACTUATOR -> actuatorScreen(body)
            }
            ui.item(body, ui.button("Cerrar sesión") { signOut("Sesión cerrada.") })
            if (role?.canControlArduino == true) root.addView(navigation())
        }
        setContentView(root)
        root.requestApplyInsets()
        if (role != null) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateUi()
    }

    private fun header(body: LinearLayout, title: String, subtitle: String) {
        ui.item(body, ui.column(5).apply {
            ui.item(this, ui.label(title, 29f, true))
            ui.item(this, ui.label(subtitle, 15f, color = ui.softInk))
        })
    }

    private fun loginForm(body: LinearLayout) {
        val card = ui.card("Iniciar sesión")
        val roles = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        Role.entries.forEach { option ->
            roles.addView(choice(option.label).apply {
                isChecked = desiredRole == option
                isEnabled = !busy
                setOnClickListener {
                    if (desiredRole != option) {
                        desiredRole = option
                        status = ""
                        render()
                        if (option == Role.DIRECTOR) {
                            checkDirectorLock(preferences.getString("endpoint", "").orEmpty(), reportError = false)
                        }
                    }
                }
            })
        }
        ui.item(card, roles)
        val user = ui.field("Usuario", TEXT, 32).apply { setText(loginNames[desiredRole].orEmpty()) }
        val password = ui.field("Contraseña", PASSWORD)
        ui.item(card, user)
        ui.item(card, password)
        val reveal = Switch(this).apply {
            setText(R.string.reveal_password)
            minHeight = ui.dp(48)
            setOnCheckedChangeListener { _, shown ->
                password.transformationMethod = if (shown) null else PasswordTransformationMethod.getInstance()
                password.setSelection(password.text.length)
                setText(if (shown) R.string.hide_password else R.string.reveal_password)
            }
        }
        ui.item(card, reveal)
        val endpoint = if (desiredRole == Role.DIRECTOR) {
            ui.field("IP#huella del celular A", TEXT, 100).apply {
                setText(preferences.getString("endpoint", ""))
                ui.item(card, this)
            }
        } else null
        val message = ui.label(status, color = ui.warning)
        if (status.isNotEmpty()) ui.item(card, message)
        val lockMessage = ui.label("", color = ui.warning)
        ui.item(card, lockMessage)
        val submit = ui.button(if (busy) "Validando…" else "Ingresar", true) {
            if (currentLoginLock(endpoint?.text?.toString()) != null) return@button
            val username = user.text.toString().trim()
            val secret = password.text.toString()
            if (username.isBlank() || secret.isEmpty()) {
                toast("Completa el usuario y la contraseña.")
                return@button
            }
            loginNames[desiredRole] = username
            when (desiredRole) {
                Role.EDUCATOR -> {
                    if (!hasAccounts) { toast("Crea las cuentas en el celular A."); return@button }
                    startLocalSession(Role.EDUCATOR, username, secret)
                }
                Role.DIRECTOR -> startDirector(username, secret, endpoint?.text.toString())
                Role.ADMIN -> {
                    if (!hasAdmin) { toast("Crea el administrador desde la cuenta de Educadora."); return@button }
                    startLocalSession(Role.ADMIN, username, secret)
                }
            }
        }
        ui.item(card, submit)
        val check = if (endpoint != null && !busy) ui.button("Comprobar si se desbloqueó") {
            checkDirectorLock(endpoint.text.toString(), reportError = true)
        }.also { ui.item(card, it) } else null
        refreshLoginControls = {
            val lock = currentLoginLock(endpoint?.text?.toString())
            lockMessage.display(lock?.message.orEmpty())
            lockMessage.visibility = if (lock == null) View.GONE else View.VISIBLE
            ui.enable(submit, !busy && lock == null)
            check?.visibility = if (lock == LoginResult.RECOVERY_REQUIRED) View.VISIBLE else View.GONE
        }
        refreshLoginControls?.invoke()
        if (!busy) ui.item(card, ui.button("Olvidé mi contraseña") {
            beginRecovery(desiredRole, endpoint?.text?.toString().orEmpty())
        })
        ui.item(body, card)
        if (desiredRole == Role.EDUCATOR && !hasAccounts && !busy) {
            ui.item(body, ui.button("Crear cuentas en este celular") {
                configuring = true
                status = ""
                render()
            })
        }
    }

    private fun beginRecovery(target: Role, address: String) {
        val endpoint = if (target == Role.DIRECTOR) {
            try {
                Endpoint.parse(address)
            } catch (_: IllegalArgumentException) {
                toast("Ingresa la IP y la huella del celular A para enviar el aviso.")
                return
            }
        } else null
        if (endpoint != null) preferences.edit().putString("endpoint", endpoint.toString()).apply()
        hideKeyboard()
        recovering = true
        busy = true
        status = "Enviando aviso de recuperación…"
        render()
        background({
            if (endpoint != null) {
                RemoteMonitor(endpoint).requestRecovery()
            } else {
                store.requestRecovery(target)
            }
        }) { result ->
            busy = false
            if (target == Role.ADMIN && hasAdmin) recoveryCode = store.newRecoveryCode()
            status = when {
                result.isFailure -> "No se pudo registrar el aviso. Si usas el celular B, verifica que el celular A comparta por Wi-Fi."
                target != Role.DIRECTOR && !hasAccounts -> "Todavía no hay cuentas configuradas en este celular."
                target == Role.ADMIN && !hasAdmin -> "Todavía no hay administrador en este celular."
                else -> "Solicitud recibida. El administrador puede revisarla en el celular A."
            }
            render()
        }
    }

    private fun setupForm(body: LinearLayout) {
        val card = ui.card("Configurar celular de la educadora")
        ui.item(card, ui.label("Crea una cuenta diferente para cada rol. Usa 10 caracteres o más por contraseña.",
            color = ui.softInk))
        val educator = ui.field("Usuario educadora", TEXT, 32)
        val educatorPassword = ui.field("Contraseña educadora", PASSWORD)
        val director = ui.field("Usuario directora", TEXT, 32)
        val directorPassword = ui.field("Contraseña directora", PASSWORD)
        listOf(educator, educatorPassword, director, directorPassword).forEach { ui.item(card, it) }
        if (status.isNotEmpty()) ui.item(card, ui.label(status, color = ui.warning))
        lateinit var save: Button
        save = ui.button("Guardar cuentas", true) {
            val first = educator.text.toString()
            val firstPassword = educatorPassword.text.toString()
            val second = director.text.toString()
            val secondPassword = directorPassword.text.toString()
            hideKeyboard()
            busy = true
            ui.enable(save, false)
            background({ store.createAccounts(first, firstPassword, second, secondPassword) }) { result ->
                busy = false
                result.onSuccess {
                    hasAccounts = true
                    configuring = false
                    status = "Cuentas creadas. Ingresa como Educadora para configurar el administrador."
                }.onFailure {
                    status = if (it is IllegalArgumentException) it.message.orEmpty()
                    else "No se pudieron crear las cuentas."
                }
                render()
            }
        }
        ui.enable(save, !busy)
        ui.item(card, save)
        ui.item(body, card)
        if (!busy) ui.item(body, ui.button("Volver") { configuring = false; status = ""; render() })
    }

    private fun adminSetup(body: LinearLayout) {
        val code = checkNotNull(recoveryCode)
        val educatorPassword = ui.field("Contraseña de Educadora", PASSWORD)
        val user = ui.field("Usuario del administrador", TEXT, 32)
        val password = ui.field("Contraseña del administrador", PASSWORD)
        val confirm = ui.field("Repite la contraseña", PASSWORD)
        val card = ui.card("Cuenta local de administrador")
        listOf(educatorPassword, user, password, confirm).forEach { ui.item(card, it) }
        recoveryCodeLabel(card, code)
        accountStatus(card)
        ui.item(card, ui.button("Guardé el código y quiero crear la cuenta", true) {
            val educator = sessionUser
            val current = educatorPassword.text.toString()
            val name = user.text.toString()
            val secret = password.text.toString()
            if (!validNewPassword(secret, confirm.text.toString())) return@button
            changeAccount(
                rejected = "No se pudo confirmar la contraseña de Educadora. Revisa los datos o solicita recuperar el acceso.",
                work = { store.createAdmin(educator, current, name, secret, code) }
            ) {
                hasAdmin = true
                recoveryCode = null
                if (role == Role.EDUCATOR) toast("Administrador creado. Puedes ingresar desde Inicio de sesión.")
            }
        }.apply { isEnabled = !busy })
        ui.item(body, card)
        accountBack(body)
    }

    private fun adminPanel(body: LinearLayout) {
        val card = ui.card("Administrar cuentas")
        val roles = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val educator = choice(Role.EDUCATOR.label)
        val director = choice(Role.DIRECTOR.label)
        roles.addView(educator)
        roles.addView(director)
        roles.check(educator.id)
        ui.item(card, roles)
        val current = ui.field("Contraseña actual del administrador", PASSWORD)
        ui.item(card, current)
        ui.item(card, ui.button("Reactivar cuenta", true) {
            val user = sessionUser
            val secret = current.text.toString()
            val target = if (roles.checkedRadioButtonId == director.id) Role.DIRECTOR else Role.EDUCATOR
            changeAccount(
                rejected = "Contraseña de administrador incorrecta o cuenta bloqueada.",
                work = { store.reactivateManagedAccount(user, secret, target) }
            ) {
                loginLocks.remove(target)
                if (role == Role.ADMIN) status = "Cuenta de ${target.label} reactivada."
            }
        }.apply { isEnabled = !busy })
        val password = ui.field("Nueva contraseña de la cuenta", PASSWORD)
        val confirm = ui.field("Repite la nueva contraseña", PASSWORD)
        listOf(password, confirm).forEach { ui.item(card, it) }
        accountStatus(card)
        ui.item(card, ui.button("Restablecer contraseña", true) {
            val user = sessionUser
            val secret = current.text.toString()
            val target = if (roles.checkedRadioButtonId == director.id) Role.DIRECTOR else Role.EDUCATOR
            val replacement = password.text.toString()
            if (!validNewPassword(replacement, confirm.text.toString())) return@button
            changeAccount(
                rejected = "Contraseña de administrador incorrecta o cuenta bloqueada.",
                work = { store.resetManagedPassword(user, secret, target, replacement) }
            ) {
                if (role == Role.ADMIN) status = "Contraseña de ${target.label} actualizada."
                loginLocks.remove(target)
            }
        }.apply { isEnabled = !busy })
        ui.item(body, card)
    }

    private fun recoveryForm(body: LinearLayout) {
        val card = ui.card("Recuperar acceso")
        val nextCode = recoveryCode
        accountStatus(card)
        if (nextCode == null) {
            val message = if (desiredRole == Role.ADMIN) {
                "La cuenta de administrador se crea desde la sesión de Educadora en el celular A."
            } else {
                "Pide al administrador que reactive tu cuenta o restablezca tu contraseña en el celular A."
            }
            ui.item(card, ui.label(message, color = ui.softInk))
        } else {
            val currentCode = ui.field("Código de recuperación guardado", PASSWORD)
            val password = ui.field("Nueva contraseña del administrador", PASSWORD)
            val confirm = ui.field("Repite la nueva contraseña", PASSWORD)
            listOf(currentCode, password, confirm).forEach { ui.item(card, it) }
            recoveryCodeLabel(card, nextCode)
            ui.item(card, ui.button("Guardé el nuevo código y quiero recuperar el acceso", true) {
                val code = currentCode.text.toString().trim()
                val replacement = password.text.toString()
                if (!validNewPassword(replacement, confirm.text.toString())) return@button
                changeAccount(
                    rejected = "El código es incorrecto o ya se usó.",
                    work = { store.recoverAdmin(code, replacement, nextCode) }
                ) {
                    recoveryCode = null
                    recovering = false
                    loginLocks.remove(Role.ADMIN)
                    status = "Contraseña actualizada. Ingresa como Administrador."
                }
            }.apply { isEnabled = !busy })
        }
        ui.item(body, card)
        accountBack(body)
    }

    private fun recoveryCodeLabel(card: LinearLayout, code: String) {
        ui.item(card, ui.label("Anota este código en un lugar seguro. Lo necesitarás para recuperar al administrador."))
        ui.item(card, ui.label(code, 17f, true))
    }

    private fun accountStatus(card: LinearLayout) {
        if (status.isNotEmpty()) ui.item(card, ui.label(status))
    }

    private fun accountBack(body: LinearLayout) {
        if (!busy) ui.item(body, ui.button("Volver") {
            recovering = false
            recoveryCode = null
            status = ""
            render()
        })
    }

    private fun validNewPassword(password: String, confirmation: String): Boolean {
        if (password.length in 10..128 && password == confirmation) return true
        toast("Escribe dos veces la misma contraseña de 10 a 128 caracteres.")
        return false
    }

    private fun changeAccount(rejected: String, work: () -> Boolean, success: () -> Unit) {
        hideKeyboard()
        busy = true
        status = ""
        render()
        background(work) { result ->
            busy = false
            result.onSuccess { changed ->
                if (changed) success() else status = rejected
            }.onFailure {
                status = if (it is IllegalArgumentException) it.message.orEmpty()
                else "No se pudo guardar el cambio de cuenta."
            }
            render()
        }
    }

    private fun startLocalSession(accountRole: Role, user: String, secret: String) {
        hideKeyboard()
        busy = true
        status = ""
        render()
        background({
            val login = store.signIn(accountRole, user, secret)
            val noticeCount = if (login == LoginResult.SUCCESS && accountRole == Role.ADMIN) {
                runCatching { store.recoveryNotices().size }.getOrDefault(0)
            } else 0
            login to noticeCount
        }) { result ->
            busy = false
            val (login, noticeCount) = result.getOrElse { LoginResult.INVALID to 0 }
            rememberLoginLock(accountRole, login)
            if (login == LoginResult.SUCCESS) {
                role = accountRole
                sessionUser = user
                recoveryNoticeCount = noticeCount
                expiresAt = SystemClock.elapsedRealtime() + SESSION_MS
                screen = Screen.CONNECTION
            } else status = when {
                result.isFailure -> "No se pudo verificar el acceso."
                login != LoginResult.RECOVERY_REQUIRED -> login.message
                else -> ""
            }
            render()
        }
    }

    private fun startDirector(user: String, secret: String, address: String) {
        val endpoint = try {
            Endpoint.parse(address)
        } catch (error: IllegalArgumentException) {
            toast(error.message.orEmpty())
            return
        }
        preferences.edit().putString("endpoint", endpoint.toString()).apply()
        ++directorLockRevision
        hideKeyboard()
        busy = true
        status = ""
        render()
        background({
            val monitor = RemoteMonitor(endpoint)
            monitor to monitor.signIn(user, secret)
        }) { result ->
            busy = false
            result.onSuccess { (monitor, token) ->
                rememberLoginLock(Role.DIRECTOR, null)
                remote = monitor
                remoteToken = token
                directorArchive = AtomicFile(File(noBackupFilesDir, "history-${endpoint.pin}.json"))
                nextHistorySync = 0L
                role = Role.DIRECTOR
                expiresAt = SystemClock.elapsedRealtime() + SESSION_MS
                screen = Screen.MONITOR
                nextPoll = 0
            }.onFailure { error ->
                status = when (error) {
                    is LoginBlocked -> {
                        directorLockAddress = endpoint.toString()
                        rememberLoginLock(Role.DIRECTOR, LoginResult.RECOVERY_REQUIRED)
                        ""
                    }
                    is Unauthorized -> if (error.lastAttempt) LoginResult.LAST_ATTEMPT.message else LoginResult.INVALID.message
                    is javax.net.ssl.SSLException -> "No se pudo establecer HTTPS. Comprueba la IP y la huella del celular A."
                    else -> "No se pudo conectar. Revisa la IP, el Wi-Fi y que A comparta el monitoreo."
                }
            }
            render()
        }
    }

    private fun rememberLoginLock(account: Role, decision: LoginResult?) {
        if (decision == LoginResult.RECOVERY_REQUIRED) loginLocks[account] = decision
        else loginLocks.remove(account)
    }

    private fun currentLoginLock(address: String?): LoginResult? {
        val lock = loginLocks[desiredRole] ?: return null
        if (desiredRole == Role.DIRECTOR &&
            !address?.trim().equals(directorLockAddress, ignoreCase = true)) return null
        return lock
    }

    private fun checkDirectorLock(address: String, reportError: Boolean) {
        val endpoint = runCatching { Endpoint.parse(address) }.getOrNull() ?: return
        val revision = ++directorLockRevision
        background({ RemoteMonitor(endpoint).loginStatus() }) { result ->
            if (revision != directorLockRevision || role != null || desiredRole != Role.DIRECTOR || busy || recovering) return@background
            result.onSuccess { lock ->
                directorLockAddress = endpoint.toString()
                rememberLoginLock(Role.DIRECTOR, lock)
                refreshLoginControls?.invoke()
                if (reportError && lock == null) toast("Puedes volver a ingresar.")
            }.onFailure {
                if (reportError) toast("No se pudo consultar el bloqueo en el celular A.")
            }
        }
    }

    private fun signOut(message: String) {
        val oldRemote = remote
        val oldToken = remoteToken
        role = null
        sessionUser = ""
        recoveryNoticeCount = 0
        administeringAccounts = false
        recoveryCode = null
        remote = null
        remoteToken = null
        directorArchive = null
        remoteSnapshot = Snapshot(null, false, null)
        pollFailures = 0
        polling = false
        frozen = null
        stopSource()
        stopShare()
        feed.reset()
        status = message
        render()
        if (oldRemote != null && oldToken != null) background({ oldRemote.signOut(oldToken) }) {}
    }

    private fun connectionScreen(body: LinearLayout) {
        if (role == Role.EDUCATOR && !hasAdmin) {
            ui.item(body, ui.button("Crear administrador") {
                recoveryCode = store.newRecoveryCode()
                status = ""
                render()
            })
        }
        val device = ui.card("Caracol del aula")
        connectionLabel = ui.label(bluetoothStatus, 16f, true)
        ui.item(device, connectionLabel!!)
        if (selectedDevice.isNotEmpty()) ui.item(device, ui.label(selectedDevice, color = ui.softInk))
        if (bluetoothTarget == null) {
            ui.item(device, ui.button("Conectar Bluetooth", true, ::selectBluetooth))
            ui.item(device, ui.button("Ajustes de Bluetooth") {
                startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            })
        } else {
            ui.item(device, ui.button("Rearmar") {
                if (!bluetoothConnected) { toast("Espera a que abra el enlace Bluetooth."); return@button }
                bluetoothReady = false
                bluetoothStatus = "Esperando confirmación del Arduino"
                actionStatus = "Esperando rearme físico."
                bluetooth?.arm()
                updateUi()
            })
            ui.item(device, ui.button("Desconectar Bluetooth") { stopSource(); render() })
        }
        ui.item(body, device)

        if (role == Role.EDUCATOR) shareCard(body)
        if (role == Role.ADMIN) {
            ui.item(body, ui.button("Administrar cuentas") {
                administeringAccounts = true
                status = ""
                render()
            })
            val notices = if (recoveryNoticeCount > 0) "Avisos de recuperación ($recoveryNoticeCount)"
                else "Avisos de recuperación"
            ui.item(body, ui.button(notices, action = ::showRecoveryNotices))
        }

        val demo = ui.card("Ensayo sin Arduino")
        ui.item(demo, ui.label("Los valores de este modo se identifican como simulación.", color = ui.softInk))
        ui.item(demo, ui.button(if (simulation) "Terminar simulación" else "Iniciar simulación") {
            val start = !simulation
            stopSource()
            if (start) {
                feed.reset()
                simulation = true
                simulationHidden = false
                bluetoothStatus = "Simulación activa"
                sampleSimulation()
            }
            render()
        })
        if (simulation) {
            val value = ui.label(getString(R.string.simulated_level, (simulationValue * 100 + 511) / 1023))
            ui.item(demo, value)
            ui.item(demo, SeekBar(this).apply {
                max = 1023
                progress = simulationValue
                contentDescription = "Nivel simulado de ruido"
                minimumHeight = ui.dp(48)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar, current: Int, fromUser: Boolean) {
                        simulationValue = current
                        value.text = getString(R.string.simulated_level, (current * 100 + 511) / 1023)
                    }
                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                })
            })
        }
        ui.item(body, demo)
    }

    private fun showRecoveryNotices() {
        if (role != Role.ADMIN) return
        background({ store.recoveryNotices() }) { result ->
            if (!visible || role != Role.ADMIN) return@background
            result.onSuccess { notices ->
                val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                val items = notices.map { formatter.format(Date(it)) }
                AlertDialog.Builder(this).setTitle("Avisos de recuperación").setPositiveButton("Cerrar", null)
                    .apply {
                        if (items.isEmpty()) setMessage("Todavía no hay solicitudes de recuperación.")
                        else setItems(items.toTypedArray(), null)
                    }.show()
            }.onFailure { toast("No se pudieron cargar los avisos.") }
        }
    }

    private fun shareCard(body: LinearLayout) {
        val share = ui.card("Segundo celular")
        ui.item(share, ui.label("Los teléfonos deben estar en la misma red Wi-Fi o en una red con acceso entre ellos.",
            color = ui.softInk))
        val current = server
        val button = if (current == null) {
            ui.button(if (shareBusy) "Iniciando enlace seguro…" else "Compartir por Wi-Fi", true, ::startShare)
        } else ui.button("Dejar de compartir") { stopShare(); render() }
        ui.enable(button, !shareBusy)
        ui.item(share, button)
        if (current != null) {
            ui.item(share, ui.label("IP y huella para la directora", 14f, true))
            ui.item(share, ui.label(current.endpoint.toString(), 13f).apply { setTextIsSelectable(true) })
            ui.item(share, ui.button("Copiar IP y huella") {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Caracol · IP y huella", current.endpoint.toString()))
                toast("IP y huella copiadas.")
            })
        }
        if (shareStatus.isNotEmpty()) ui.item(share, ui.label(shareStatus, color = ui.warning))
        ui.item(body, share)
    }

    private fun startShare() {
        val address = wifiAddress(this)
        if (address == null) { toast("Conecta este teléfono a una red Wi-Fi IPv4."); return }
        shareBusy = true
        shareStatus = ""
        val attempt = ++shareEpoch
        render()
        background({
            MonitorServer(address, store, feed) {
                main.post {
                    if (visible && attempt == shareEpoch && role == Role.EDUCATOR) {
                        toast("Nueva solicitud de recuperación. El administrador puede verla en Avisos de recuperación.")
                    }
                }
            }
        }) { result ->
            if (attempt != shareEpoch || role != Role.EDUCATOR || !visible) {
                result.getOrNull()?.close()
                return@background
            }
            shareBusy = false
            result.onSuccess { server = it }.onFailure { shareStatus = "No se pudo abrir el monitor HTTPS." }
            render()
        }
    }

    private fun stopShare() {
        ++shareEpoch
        shareBusy = false
        shareStatus = ""
        server?.close()
        server = null
    }

    @SuppressLint("MissingPermission")
    private fun selectBluetooth() {
        if (role?.canControlArduino != true) return
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), BLUETOOTH_REQUEST)
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            toast("Activa Bluetooth en Ajustes.")
            return
        }
        val bonded = try {
            val preferred = preferences.getString("bluetooth", "")
            adapter.bondedDevices.sortedWith(compareByDescending<BluetoothDevice> { it.address == preferred }
                .thenBy { it.name.orEmpty() })
        } catch (_: SecurityException) {
            toast("Vuelve a conceder el permiso de Bluetooth en Ajustes.")
            return
        }
        if (bonded.isEmpty()) {
            toast("Vincula el HC-05 en Ajustes de Bluetooth.")
            return
        }
        val names = bonded.map { (it.name ?: "Dispositivo Bluetooth") + " · " + it.address.takeLast(8) }
        AlertDialog.Builder(this).setTitle("Dispositivos vinculados")
            .setItems(names.toTypedArray()) { _, index ->
                connectBluetooth(bonded[index], names[index])
            }.setNegativeButton("Cancelar", null).show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == BLUETOOTH_REQUEST) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) selectBluetooth()
            else toast("Bluetooth necesita el permiso Dispositivos cercanos.")
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectBluetooth(device: BluetoothDevice, displayName: String) {
        if (role?.canControlArduino != true) return
        stopSource()
        feed.reset()
        selectedDevice = displayName
        bluetoothTarget = device
        preferences.edit().putString("bluetooth", device.address).apply()
        openBluetooth(device)
    }

    private fun openBluetooth(device: BluetoothDevice) {
        val attempt = ++bluetoothEpoch
        bluetooth = try {
            BluetoothIo(device) { event ->
                main.post { if (attempt == bluetoothEpoch && visible) onBluetooth(event) }
            }
        } catch (_: Exception) {
            retryBluetooth()
            return
        }
        bluetoothStatus = "Conectando…"
        bluetooth?.start()
        main.postDelayed({
            if (attempt == bluetoothEpoch && !bluetoothReady) {
                retryBluetooth()
            }
        }, 10_000)
        render()
    }

    private fun retryBluetooth() {
        val device = bluetoothTarget ?: return
        val attempt = ++bluetoothEpoch
        bluetooth?.close()
        bluetooth = null
        bluetoothConnected = false
        bluetoothReady = false
        clearPending()
        feed.disconnect()
        val delaySeconds = (1 shl bluetoothFailures).coerceAtMost(15)
        bluetoothFailures = (bluetoothFailures + 1).coerceAtMost(4)
        bluetoothStatus = "Reconexión Bluetooth en ${delaySeconds} s"
        updateUi()
        main.postDelayed({
            if (attempt == bluetoothEpoch && visible && role?.canControlArduino == true) {
                openBluetooth(device)
            }
        }, delaySeconds * 1000L)
    }

    private fun onBluetooth(event: BluetoothIo.Event) {
        when (event) {
            BluetoothIo.Event.Connected -> {
                bluetoothConnected = true
                bluetoothStatus = "Vinculado · esperando al Arduino"
            }
            BluetoothIo.Event.Stale -> {
                retryBluetooth()
            }
            BluetoothIo.Event.Disconnected -> {
                retryBluetooth()
            }
            is BluetoothIo.Event.Data -> when (val data = event.message) {
                SerialMessage.Ready -> {
                    bluetoothReady = true
                    bluetoothFailures = 0
                    bluetoothStatus = "En servicio"
                }
                SerialMessage.Boot -> {
                    if (bluetoothReady) retryBluetooth()
                }
                is SerialMessage.Telemetry -> {
                    if (!data.reading.armed) {
                        retryBluetooth()
                        return
                    }
                    publish(data.reading)
                }
                is SerialMessage.Buffered -> if (bluetoothReady) saveReading(data.reading)
                is SerialMessage.Ack -> if (pending == data.id) {
                    pending = null
                    actionStatus = when (data.result) {
                        "OK" -> "Orden confirmada por el Arduino."
                        "RUIDO" -> "Mostrar rechazado por nivel alto."
                        else -> "Orden rechazada. El Arduino está en estado seguro."
                    }
                }
            }
        }
        updateUi()
    }

    private fun clearPending() {
        if (pending != null) actionStatus = "Orden sin confirmación."
        pending = null
    }

    private fun stopSource() {
        ++bluetoothEpoch
        bluetoothTarget = null
        bluetoothFailures = 0
        bluetooth?.close()
        bluetooth = null
        bluetoothConnected = false
        bluetoothReady = false
        bluetoothStatus = "Desconectado"
        clearPending()
        simulation = false
        feed.disconnect()
    }

    private fun sampleSimulation() {
        val alarm = simulationValue >= NOISE_THRESHOLD
        publish(Reading(++simulationSequence, simulationValue, simulationHidden || alarm, alarm, true, true))
        nextSample = SystemClock.elapsedRealtime() + 1_000
    }

    private fun publish(reading: Reading) {
        feed.publish(reading)
        saveReading(reading)
    }

    private fun saveReading(reading: Reading) {
        writes.execute {
            runCatching { store.record(reading) }.onFailure {
                main.post { if (visible && role?.canControlArduino == true) toast("No se pudo guardar una lectura.") }
            }
        }
    }

    private fun monitorScreen(body: LinearLayout) {
        val card = ui.card("Nivel simulado")
        monitorValue = ui.label("—", 52f, true, ui.primary)
        monitorProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(ui.primary)
            contentDescription = "Porcentaje de nivel simulado"
        }
        monitorDetail = ui.label("", 16f, true)
        monitorSource = ui.label("", 14f, color = ui.softInk)
        listOf(monitorValue, monitorProgress, monitorDetail, monitorSource).forEach { ui.item(card, it!!) }
        ui.item(body, card)
        val live = Switch(this).apply {
            setText(R.string.live_mode)
            minHeight = ui.dp(48)
            isChecked = frozen == null
            setOnCheckedChangeListener { _, checked ->
                frozen = if (checked) null else currentSnapshot()
                nextPoll = 0
                updateUi()
            }
        }
        ui.item(body, live)
        ui.item(body, ui.button("Ver historial", action = ::showHistory))
    }

    private fun actuatorScreen(body: LinearLayout) {
        val card = ui.card("Orden manual")
        val radios = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        Action.entries.forEach { action ->
            radios.addView(choice(action.label).apply {
                isChecked = selectedAction == action
                setOnClickListener { selectedAction = action }
            })
        }
        ui.item(card, radios)
        sendButton = ui.button("Enviar al caracol", true, ::sendAction)
        ui.item(card, sendButton!!)
        actionLabel = ui.label(actionStatus, color = ui.softInk)
        ui.item(card, actionLabel!!)
        ui.item(body, card)
        ui.item(body, ui.label("Mostrar se admite con nivel bajo. La alerta de ruido y el estado seguro tienen prioridad.",
            color = ui.softInk))
    }

    private fun sendAction() {
        if (role?.canControlArduino != true || !feed.snapshot().fresh || pending != null) return
        if (simulation) {
            if (selectedAction == Action.SHOW && simulationValue >= NOISE_THRESHOLD) {
                actionStatus = "Mostrar rechazado por nivel alto (simulación)."
            } else {
                simulationHidden = selectedAction == Action.HIDE
                actionStatus = "Orden confirmada por la simulación."
            }
            sampleSimulation()
        } else {
            val link = bluetooth ?: return
            if (!bluetoothReady || feed.snapshot().reading?.armed != true) return
            commandId = commandId % 60_000 + 1
            val id = commandId
            val attempt = bluetoothEpoch
            pending = id
            actionStatus = "Esperando confirmación…"
            link.send(selectedAction, id)
            main.postDelayed({
                if (attempt == bluetoothEpoch && pending == id) {
                    clearPending()
                    updateUi()
                }
            }, 2_000)
        }
        updateUi()
    }

    private fun poll() {
        val source = remote ?: return
        val token = remoteToken ?: return
        if (polling) return
        polling = true
        val started = SystemClock.elapsedRealtime()
        val archive = directorArchive?.takeIf { started >= nextHistorySync }
        background({ source.snapshot(token) }) { result ->
            if (remote !== source || token != remoteToken) return@background
            polling = false
            result.onSuccess {
                remoteSnapshot = it
                remoteObservedAt = SystemClock.elapsedRealtime()
                pollFailures = 0
                nextPoll = started + 1_000
                if (archive != null) {
                    nextHistorySync = started + 10_000
                    background({
                        val records = source.history(token)
                        val payload = JSONArray(records.map(Reading::json)).toString().toByteArray(Charsets.UTF_8)
                        synchronized(historySyncLock) {
                            val output = archive.startWrite()
                            try {
                                output.write(payload)
                                archive.finishWrite(output)
                            } catch (error: Exception) {
                                archive.failWrite(output)
                                throw error
                            }
                        }
                    }) { sync ->
                        if (remote === source && remoteToken == token && sync.isFailure) {
                            nextHistorySync = SystemClock.elapsedRealtime() + 5_000
                        }
                    }
                }
            }.onFailure {
                if (it is Unauthorized) { signOut("La sesión de monitoreo terminó."); return@background }
                remoteSnapshot = currentSnapshot().copy(online = false)
                remoteObservedAt = SystemClock.elapsedRealtime()
                pollFailures = (pollFailures + 1).coerceAtMost(4)
                nextPoll = remoteObservedAt + minOf(5_000, 1_000 * (1 shl (pollFailures - 1)))
            }
            updateUi()
        }
    }

    private fun currentSnapshot(): Snapshot {
        if (role != Role.DIRECTOR) return feed.snapshot()
        return remoteSnapshot.copy(ageMs = remoteSnapshot.ageMs?.plus(
            (SystemClock.elapsedRealtime() - remoteObservedAt).coerceAtLeast(0)
        ))
    }

    private fun showHistory() {
        val currentRole = role ?: return
        val source = remote
        val token = remoteToken
        val archive = directorArchive
        background({
            if (currentRole.canControlArduino) store.recent() to false
            else try {
                requireNotNull(source).history(requireNotNull(token)).take(30) to false
            } catch (error: java.io.IOException) {
                if (error is Unauthorized || error is javax.net.ssl.SSLException || archive == null) throw error
                val saved = synchronized(historySyncLock) { archive.readFully() }
                Reading.listFromJson(JSONArray(String(saved, Charsets.UTF_8))).take(30) to true
            }
        }) { result ->
            if (!visible || role != currentRole || token != remoteToken) return@background
            result.onSuccess { (rows, cached) ->
                val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                val items = rows.map { reading ->
                    val state = if (!reading.armed) "Seguro" else if (reading.hidden) "Escondido" else "Feliz"
                    formatter.format(Date(reading.capturedAt)) + " · "+ reading.percent + " % · " + state +
                        if (reading.simulated) " · Simulación" else " · Arduino"
                }
                val title = if (cached) "Últimas lecturas guardadas sin conexión" else "Últimas lecturas"
                val dialog = AlertDialog.Builder(this).setTitle(title).setPositiveButton("Cerrar", null)
                if (items.isEmpty()) dialog.setMessage("Todavía no hay lecturas guardadas.")
                else dialog.setItems(items.toTypedArray(), null)
                dialog.show()
            }.onFailure {
                if (it is Unauthorized) signOut("La sesión de monitoreo terminó.")
                else toast("No se pudo consultar el historial.")
            }
        }
    }

    private fun navigation(): LinearLayout = ui.row().apply {
        setPadding(ui.dp(10), ui.dp(8), ui.dp(10), ui.dp(9))
        val entries = listOf(Screen.CONNECTION to "Conexión", Screen.MONITOR to "Monitoreo", Screen.ACTUATOR to "Activador")
        entries.forEachIndexed { index, (destination, text) ->
            ui.weighted(this, ui.button(text, destination == screen) {
                if (screen != destination) { frozen = null; screen = destination; render() }
            }.apply { isSelected = destination == screen; setPadding(ui.dp(4), 0, ui.dp(4), 0) }, if (index == 0) 0 else 6)
        }
    }

    private fun updateUi() {
        connectionLabel.display(bluetoothStatus)
        val current = frozen ?: currentSnapshot()
        val reading = current.reading
        monitorValue.display(reading?.let { it.percent.toString() + " %" } ?: "—")
        monitorProgress?.progress = reading?.percent ?: 0
        val freshness = when {
            frozen != null -> "Vista pausada"
            reading == null -> "Sin lecturas"
            !current.fresh -> "Datos desactualizados"
            else -> "Actualizado hace " + ((current.ageMs ?: 0) / 1000) + " s"
        }
        val detail = when {
            reading == null -> if (role == Role.DIRECTOR) "Esperando datos de la educadora" else "Esperando datos del caracol"
            !reading.armed -> "Caracol escondido · Estado seguro"
            else -> (if (reading.hidden) "Caracol escondido" else "Caracol feliz") +
                (if (reading.alarm) " · Nivel alto" else " · Calma")
        }
        monitorDetail.display(if (reading != null && !current.fresh) "Último estado: $detail" else detail)
        val detailColor = if (reading?.alarm == true) ui.warning else ui.positive
        if (monitorDetail?.currentTextColor != detailColor) monitorDetail?.setTextColor(detailColor)
        monitorSource.display(freshness + when {
            reading?.simulated == true -> " · Simulación"
            reading != null -> " · Arduino"
            else -> ""
        })
        actionLabel.display(actionStatus)
        val local = feed.snapshot()
        ui.enable(sendButton, role?.canControlArduino == true && pending == null && local.fresh &&
            (simulation || (bluetoothReady && local.reading?.armed == true)))
    }

    private fun TextView?.display(value: String) {
        if (this != null && text.toString() != value) text = value
    }

    private fun choice(label: String) = RadioButton(this).apply {
        id = View.generateViewId()
        text = label
        minHeight = ui.dp(48)
        setTextColor(ui.ink)
    }

    private fun hideKeyboard() {
        currentFocus?.let { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        io.execute {
            val result = runCatching(work)
            main.post {
                if (!isDestroyed) done(result)
                else (result.getOrNull() as? MonitorServer)?.close()
            }
        }
    }

    companion object {
        private const val BLUETOOTH_REQUEST = 10
        private const val TEXT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        private const val PASSWORD = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
}
