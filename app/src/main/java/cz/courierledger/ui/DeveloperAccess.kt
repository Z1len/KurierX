package cz.courierledger.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import cz.courierledger.security.BiometricGate
import cz.courierledger.security.PinManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only holds a continuation to open an editor or confirmation, never a database mutation.
 * Both the continuation and the PIN disappear when the owning screen leaves composition. */
internal class DeveloperAccess {
    class Request(val reason: String, val open: () -> Unit)

    var pending by mutableStateOf<Request?>(null)
        private set

    fun request(unlocked: Boolean, reason: String, open: () -> Unit) {
        if (pending != null) return
        if (unlocked) open() else pending = Request(reason, open)
    }

    fun dismiss(request: Request) {
        if (pending === request) pending = null
    }

    fun accept(request: Request, unlock: () -> Unit) {
        if (pending !== request) return
        pending = null
        unlock()
        request.open()
    }
}

@Composable
internal fun rememberDeveloperAccess(
    unlocked: Boolean, onUnlocked: () -> Unit, owner: Any = Unit
): (String, () -> Unit) -> Unit {
    val access = remember(owner) { DeveloperAccess() }
    access.pending?.let { request ->
        key(request) {
            DeveloperAuthDialog(request.reason,
                onDismiss = { access.dismiss(request) },
                onVerified = { access.accept(request, onUnlocked) })
        }
    }
    return { reason, open -> access.request(unlocked, reason, open) }
}

internal fun pinDigits(value: String) = value.filter { it in '0'..'9' }.take(6)

@Composable
private fun DeveloperAuthDialog(reason: String, onDismiss: () -> Unit, onVerified: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? FragmentActivity
    val manager = remember { PinManager(context.applicationContext) }
    val creating = remember { !manager.hasPin() }
    val biometric = remember(activity) {
        !creating && activity != null && BiometricGate.canAuthenticate(activity)
    }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    // Never persist PIN digits in a saved instance state or ViewModel.
    var pin by remember { mutableStateOf("") }
    var repeatPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun submit(value: String) {
        if (busy || value.length != 6 || (creating && repeatPin.length != 6)) return
        if (creating && value != repeatPin) {
            repeatPin = ""
            error = "PIN не совпадают"
            second.requestFocus()
            return
        }
        busy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.Default) {
                    if (creating && !manager.hasPin()) {
                        manager.setPin(value)
                        true
                    } else manager.verify(value)
                }
                pin = ""
                repeatPin = ""
                if (ok) onVerified() else error = "Неверный PIN. Попробуй ещё раз."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                pin = ""
                repeatPin = ""
                error = "Не удалось проверить PIN. Попробуй ещё раз."
            } finally { busy = false }
        }
    }

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!creating || !busy) onDismiss() },
        title = { Text("Расширенный режим") },
        text = {
            val keyboard = LocalSoftwareKeyboardController.current
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(reason, style = MaterialTheme.typography.titleSmall)
                Text(if (creating) "Задай PIN из 6 цифр и повтори его." else "Введи 6 цифр PIN.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = pin, onValueChange = { input ->
                        if (!busy) {
                            pin = pinDigits(input)
                            error = null
                            if (pin.length == 6) {
                                if (creating) second.requestFocus() else submit(pin)
                            }
                        }
                    },
                    label = { Text(if (creating) "Новый PIN" else "PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword,
                        imeAction = if (creating) ImeAction.Next else ImeAction.Done),
                    keyboardActions = KeyboardActions(onNext = { if (creating) second.requestFocus() }, onDone = { submit(pin) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(first)
                )
                if (creating) OutlinedTextField(
                    value = repeatPin, onValueChange = { if (!busy) { repeatPin = pinDigits(it); error = null } },
                    label = { Text("Повтори PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit(pin) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(second)
                )
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (biometric && activity != null) {
                    OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        busy = true
                        error = null
                        pin = ""
                        keyboard?.hide()
                        try {
                            BiometricGate.authenticate(activity) { ok, message ->
                                // The dialog scope is cancelled when dismissed, including during biometric auth.
                                scope.launch {
                                    busy = false
                                    if (ok) onVerified() else error = message
                                }
                            }
                        } catch (_: Exception) {
                            busy = false
                            error = "Биометрия недоступна. Введи PIN."
                        }
                    }) { Text("Войти по биометрии") }
                }
            }
            LaunchedEffect(Unit) {
                first.requestFocus()
                keyboard?.show()
            }
        },
        confirmButton = {
            if (creating) Button(onClick = { submit(pin) },
                enabled = !busy && pin.length == 6 && repeatPin.length == 6) { Text("Создать и войти") }
        },
        dismissButton = { TextButton(enabled = !creating || !busy, onClick = onDismiss) { Text("Отмена") } }
    )
}
