package cz.courierledger.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import cz.courierledger.security.*
import kotlinx.coroutines.launch

@Composable
fun KurierXLicenseGate(manager: LicenseManager, content: @Composable (LicenseState) -> Unit) {
    val state by manager.state.collectAsState()
    val locked by manager.locked.collectAsState()
    DisposableEffect(manager) {
        manager.start()
        onDispose { manager.stop() }
    }
    when (val s = state) {
        LicenseState.Loading -> FullCenterMessage("KurierX", "Проверяем лицензию…")
        is LicenseState.NeedsActivation -> ActivationScreen(manager, s.message)
        is LicenseState.Active -> if (locked) ReturnByPin(manager) else content(s)
        LicenseState.OwnerSignIn -> OwnerReturnScreen(manager)
        LicenseState.Owner -> if(locked) ReturnByPin(manager) else content(s)
        is LicenseState.Blocked -> BlockedLicenseScreen(s)
        is LicenseState.Error -> ErrorLicenseScreen(manager, s.message)
    }
}

@Composable
private fun ActivationScreen(manager: LicenseManager, initialMessage: String?) {
    val scope = rememberCoroutineScope()
    var step by remember { mutableIntStateOf(1) }
    var first by remember { mutableStateOf("") }
    var last by remember { mutableStateOf("") }
    var courierId by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var error by remember(initialMessage) { mutableStateOf(initialMessage) }
    var busy by remember { mutableStateOf(false) }
    var ownerLogin by remember { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("KurierX", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(6.dp))
            Text(if (step == 1) "Регистрация устройства" else "Ключ доступа", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))

            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (step == 1) {
                        OutlinedTextField(first, { first = it.take(40) }, label = { Text("Имя латиницей") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(last, { last = it.take(50) }, label = { Text("Фамилия латиницей") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(courierId, { courierId = it.take(30) }, label = { Text("Код курьера") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(cz.courierledger.capacity.phoneView(phone),{phone=it.filter(Char::isDigit).take(9)},prefix={Text("+420 ")},label={Text("Чешский телефон · 9 цифр")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Phone))
                        OutlinedTextField(email,{email=it.take(254)},label={Text("Email")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Email))
                        Button(
                            onClick = { error = null; step = 2 },
                            enabled = first.isNotBlank() && last.isNotBlank() && courierId.isNotBlank() && cz.courierledger.capacity.czechPhone(phone)!=null && cz.courierledger.capacity.contactEmail(email)!=null,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Продолжить") }
                    } else {
                        Text("${first.trim()} ${last.trim()} · #${courierId.trim()}", fontWeight = FontWeight.SemiBold)
                        Text("Устройство: ${manager.deviceLabel()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            key, { key = it.uppercase().take(32) },
                            label = { Text("KX-XXXX-XXXX-XXXX") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                busy = true; error = null
                                scope.launch {
                                    runCatching { manager.activate(first, last, courierId, key,phone,email) }
                                        .onFailure { error = it.message ?: "Не удалось активировать KurierX" }
                                    busy = false
                                }
                            },
                            enabled = key.length >= 12 && !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (busy) "Активация…" else "Активировать KurierX") }
                        TextButton(enabled = !busy, onClick = { step = 1 }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Изменить данные") }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Spacer(Modifier.height(12.dp))
            TextButton(enabled = !busy, onClick = { ownerLogin = true }) {
                Icon(Icons.Rounded.AdminPanelSettings, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Вход владельца")
            }
        }
    }

    if (ownerLogin) OwnerLoginDialog(manager, onDismiss = { ownerLogin = false })
}

@Composable
private fun OwnerReturnScreen(manager: LicenseManager) {
    var login by remember { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("KurierX", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
            Text("Войди с почтой и паролем владельца, чтобы вернуться к своим данным на этом телефоне.",
                Modifier.padding(vertical = 14.dp))
            Button(onClick = { login = true }, modifier = Modifier.fillMaxWidth()) { Text("Вход владельца") }
        }
    }
    if (login) OwnerLoginDialog(manager, onDismiss = { login = false })
}

@Composable
private fun OwnerLoginDialog(manager: LicenseManager, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("KurierX Owner") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true)
                OutlinedTextField(password, { password = it }, label = { Text("Пароль") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(enabled = email.isNotBlank() && password.isNotBlank() && !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    runCatching { manager.signInOwner(email, password) }
                        .onSuccess { onDismiss() }
                        .onFailure { error = it.message ?: "Ошибка входа" }
                    busy = false
                }
            }) { Text(if (busy) "Вход…" else "Войти") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Отмена") } }
    )
}

@Composable
private fun BlockedLicenseScreen(state: LicenseState.Blocked) {
    FullCenterMessage(
        if (state.status == "FROZEN") "Доступ приостановлен" else "Доступ заблокирован",
        state.message
    )
}

@Composable
private fun ErrorLicenseScreen(manager: LicenseManager, message: String) {
    val scope = rememberCoroutineScope()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.height(12.dp)); Text("KurierX", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp)); Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp)); Button(onClick = { scope.launch { manager.start() } }) { Text("Повторить") }
        }
    }
}

@Composable
private fun FullCenterMessage(title: String, message: String) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp)); Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun AccountScreen(manager: LicenseManager, state: LicenseState, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val authorize = rememberDeveloperAccess(false, {})
    val trainer by manager.trainer.collectAsState()
    var confirmExit by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun leave(full: Boolean) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            runCatching { if (full) manager.signOutOwner() else manager.lock() }
                .onFailure { error = "Не удалось выйти. Проверь сессию и попробуй снова." }
            busy = false
        }
    }

    if (confirmExit) AlertDialog(
        onDismissRequest = { confirmExit = false },
        title = { Text("Выйти из аккаунта владельца?") },
        text = { Text("Данные сохранятся. Для следующего входа понадобятся интернет, почта и пароль владельца.") },
        confirmButton = { Button(onClick = { confirmExit = false; leave(true) }) { Text("Выйти") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Отмена") } }
    )

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { AppBackHeader("Аккаунт", onBack = onBack) }
        item {
            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    when (state) {
                        is LicenseState.Active -> {
                            Text("${state.profile.firstName} ${state.profile.lastName}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text("Courier #${state.profile.courierId}")
                            if (trainer) TrainerBadge()
                            Text("● Лицензия активна", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                            HorizontalDivider()
                            Text(manager.deviceLabel(), fontWeight = FontWeight.SemiBold)
                            Text("Device code: ${manager.currentDeviceCode()}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LicenseState.Owner -> {
                            Text("KurierX Owner", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text("● OWNER", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Text(manager.deviceLabel(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> Text("Нет активной сессии")
                    }
                    if (state is LicenseState.Active) {
                        var contacts by remember(state.profile.uid){mutableStateOf(false)}
                        var contactData by remember(state.profile.uid){mutableStateOf<Map<String,Any?>>(emptyMap())}
                        DisposableEffect(state.profile.uid){val l=FirebaseFirestore.getInstance().collection("capacity").document("live").collection("people").document(state.profile.uid).addSnapshotListener{d,_->contactData=d?.data.orEmpty()};onDispose{l.remove()}}
                        OutlinedButton(onClick={contacts=true}){Text("Телефон и email")}
                        if(contacts)cz.courierledger.capacity.ContactDialog(state.profile,contactData,{contacts=false})
                        TeamStatus(state.profile.uid)
                    }
                    if (state is LicenseState.Active || state == LicenseState.Owner) {
                        HorizontalDivider()
                        Text("Заблокируй приложение и вернись в тот же аккаунт по PIN на этом телефоне. Не удаляй приложение и не очищай его данные.",
                            style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled = !busy, onClick = {
                            authorize("Блокировка приложения с сохранением сессии") { leave(false) }
                        }, modifier = Modifier.fillMaxWidth()) { Text("Заблокировать до ввода PIN") }
                        if (state == LicenseState.Owner) {
                            TextButton(enabled = !busy, onClick = { confirmExit = true },
                                modifier = Modifier.fillMaxWidth()) { Text("Выйти из аккаунта владельца") }
                        }
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

@Composable
fun OwnerControlScreen(manager: LicenseManager, onBack: () -> Unit) {
    val context=LocalContext.current
    val db = remember { FirebaseFirestore.getInstance() }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var users by remember { mutableStateOf<List<OwnerUserRecord>>(emptyList()) }
    var devices by remember { mutableStateOf<List<OwnerDeviceRecord>>(emptyList()) }
    var keys by remember { mutableStateOf<List<OwnerKeyRecord>>(emptyList()) }
    var selected by remember { mutableStateOf<OwnerUserRecord?>(null) }
    var generatedKey by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var newTrainer by remember { mutableStateOf(false) }
    var newTest by remember { mutableStateOf(false) }
    var newCoordinator by remember { mutableStateOf(false) }
    var newThree by remember { mutableStateOf(false) }
    var toggle by remember { mutableStateOf<OwnerKeyRecord?>(null) }
    var keyToDelete by remember { mutableStateOf<OwnerKeyRecord?>(null) }

    DisposableEffect(Unit) {
        val regs = mutableListOf<ListenerRegistration>()
        regs += db.collection("users").addSnapshotListener { snap, _ ->
            users = snap?.documents.orEmpty().map { d -> OwnerUserRecord(d.id, d.getString("firstName").orEmpty(), d.getString("lastName").orEmpty(), d.getString("courierId").orEmpty(), d.getString("deviceId").orEmpty(), d.getString("activationKeyId").orEmpty(), d.getString("status") ?: "?") }.sortedBy { it.firstName }
        }
        regs += db.collection("devices").addSnapshotListener { snap, _ ->
            devices = snap?.documents.orEmpty().map { d -> OwnerDeviceRecord(d.id, d.getString("uid").orEmpty(), d.getString("manufacturer").orEmpty(), d.getString("model").orEmpty(), d.getString("androidVersion").orEmpty(), d.getString("appVersion").orEmpty(), d.getString("status") ?: "?") }
        }
        regs += db.collection("activation_keys").addSnapshotListener { snap, _ ->
            keys = snap?.documents.orEmpty().map { d -> OwnerKeyRecord(d.id, d.getString("displayKey").orEmpty(), d.getString("status") ?: "?", d.getString("userId"), d.getString("deviceId"), d.getBoolean("trainer") == true) }
        }
        onDispose { regs.forEach { it.remove() } }
    }

    val active = users.count { it.status == "ACTIVE" }
    val frozen = users.count { it.status == "FROZEN" }
    val blacklisted = users.count { it.status == "BLACKLISTED" }
    val unused = keys.count { it.status == "UNUSED" }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { AppBackHeader("KurierX Control", "OWNER · Firebase", onBack) }
        item {
            ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Пользователей ${users.size} · активных $active · заморожено $frozen · blacklist $blacklisted", fontWeight = FontWeight.SemiBold)
                    Text("Неиспользованных ключей: $unused", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Ключ для Školitel",Modifier.weight(1f),fontWeight=FontWeight.Bold)
                        Switch(newTrainer,{ newTrainer=it }, enabled=!busy)
                    }
                    listOf("Для теста (веб, отдельные данные)" to 0,"Координатор (веб-панель)" to 1,"Право 06:30 · 3 кольца" to 2).forEach { (label,n) ->
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text(label,Modifier.weight(1f));Switch(when(n){0->newTest;1->newCoordinator;else->newThree},{when(n){0->newTest=it;1->newCoordinator=it;else->newThree=it}},enabled=!busy)}
                    }
                    OutlinedButton(onClick={context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(cz.courierledger.capacity.CAPACITY_URL)))}){Text("Планирование и демо на сайте")}
                    Button(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            runCatching { manager.generateActivationKey(newTrainer,newTest,newCoordinator,newThree) }
                                .onSuccess { generatedKey = it; newTrainer=false; clipboard.setText(AnnotatedString(it)); message = "✓ Ключ создан и скопирован" }
                                .onFailure { message = it.message }
                            busy = false
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Создаю…" else "+ Создать ключ") }
                    generatedKey?.let { key ->
                        Surface(shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha=.45f)), color = MaterialTheme.colorScheme.primary.copy(alpha=.08f), modifier = Modifier.fillMaxWidth().clickable { clipboard.setText(AnnotatedString(key)) }) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(key, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                Icon(Icons.Rounded.ContentCopy, null)
                            }
                        }
                    }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (it.startsWith("✓")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
                }
            }
        }
        item { Text("Пользователи", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        if (users.isEmpty()) item { Text("После первой активации курьер автоматически появится здесь.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(users, key = { it.uid }) { u ->
            val device = devices.firstOrNull { it.deviceId == u.deviceId }
            val key = keys.firstOrNull { it.keyId == u.activationKeyId }
            ElevatedCard(Modifier.fillMaxWidth().clickable { selected = u }, shape = RoundedCornerShape(18.dp)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("${u.firstName} ${u.lastName}", fontWeight = FontWeight.Bold)
                            if (key?.trainer == true) TrainerBadge()
                        }
                        Text(u.status, color = when(u.status){"ACTIVE"->MaterialTheme.colorScheme.primary;"FROZEN"->MaterialTheme.colorScheme.tertiary;else->MaterialTheme.colorScheme.error}, fontWeight = FontWeight.SemiBold)
                    }
                    Text("Courier #${u.courierId}")
                    Text(listOf(device?.manufacturer, device?.model).filterNotNull().joinToString(" ").ifBlank { "Устройство неизвестно" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!key?.displayKey.isNullOrBlank()) Text(key!!.displayKey, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { Text("Ключи", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        items(keys, key = { it.keyId }) { k ->
            Surface(Modifier.fillMaxWidth().clickable { toggle=k }, shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.55f)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(k.displayKey.ifBlank { "••••${k.keyId.takeLast(4)}" }, fontWeight = FontWeight.SemiBold)
                        if(k.trainer) TrainerBadge()
                        Text(k.status, style = MaterialTheme.typography.bodySmall, color = if (k.status == "UNUSED") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (k.displayKey.isNotBlank()) {
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(k.displayKey))
                            message = "✓ Ключ скопирован"
                        }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Скопировать ключ")
                        }
                    }
                    IconButton(
                        enabled = k.status == "UNUSED" && !busy,
                        onClick = { keyToDelete = k }
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Удалить ключ",
                            tint = if (k.status == "UNUSED") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .35f)
                        )
                    }
                }
            }
        }
    }

    selected?.let { user ->
        val linked = keys.firstOrNull { it.keyId == user.activationKeyId && it.userId == user.uid }
        OwnerUserDialog(manager, user, devices.firstOrNull { it.deviceId == user.deviceId },
            linked, { toggle = it }, onDismiss = { selected = null }, onChanged = { selected = null })
    }
    toggle?.let { k ->
        val grant = !k.trainer
        AlertDialog(onDismissRequest={ if(!busy) toggle=null },
            title={ Text(if(grant) "Назначить Školitel?" else "Убрать роль Školitel?") },
            text={ Text(k.displayKey + "\n" + (users.find { it.uid == k.userId }?.let { it.firstName+" "+it.lastName } ?: "При активации ключа")) },
            confirmButton={ Button(enabled=!busy,onClick={
                busy=true
                scope.launch {
                    runCatching { manager.setTrainer(k.keyId,grant,k.userId) }
                        .onSuccess { message="✓ Роль обновлена" }
                        .onFailure { message=it.message }
                    toggle=null
                    busy=false
                }
            }) { Text(if(grant) "Назначить" else "Убрать") } },
            dismissButton={TextButton(enabled=!busy,onClick={toggle=null}){Text("Отмена")}})
    }
    if(message != null && message?.startsWith("✓")==false)
        AlertDialog(onDismissRequest={message=null}, text={Text(message.orEmpty())},
            confirmButton={TextButton(onClick={message=null}){Text("Закрыть")}})
}

@Composable
private fun OwnerUserDialog(manager: LicenseManager, user: OwnerUserRecord, device: OwnerDeviceRecord?, linked: OwnerKeyRecord?, onRole:(OwnerKeyRecord)->Unit, onDismiss: () -> Unit, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var first by remember(user.uid) { mutableStateOf(user.firstName) }
    var last by remember(user.uid) { mutableStateOf(user.lastName) }
    var courier by remember(user.uid) { mutableStateOf(user.courierId) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${user.firstName} ${user.lastName}") },
        text = {
            Column(Modifier.heightIn(max=560.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                linked?.let { k ->
                    if (k.trainer) TrainerBadge()
                    OutlinedButton({ onRole(k) }, Modifier.fillMaxWidth()) { Text(if(k.trainer) "Убрать роль Školitel" else "Назначить Školitel") }
                }
                OutlinedTextField(first,{first=it.take(40)},label={Text("Имя")},singleLine=true)
                OutlinedTextField(last,{last=it.take(50)},label={Text("Фамилия")},singleLine=true)
                OutlinedTextField(courier,{courier=it.take(30)},label={Text("Courier ID")},singleLine=true)
                Text("${device?.manufacturer.orEmpty()} ${device?.model.orEmpty()} · Android ${device?.androidVersion.orEmpty()}", style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
                Button(modifier=Modifier.fillMaxWidth(), onClick={scope.launch{runCatching{manager.updateUser(user.uid,first,last,courier)}.onSuccess{onChanged()}.onFailure{error=it.message}}}){Text("Сохранить данные")}
                if(user.status=="FROZEN") Button(modifier=Modifier.fillMaxWidth(),onClick={scope.launch{runCatching{manager.setUserStatus(user,"ACTIVE")}.onSuccess{onChanged()}.onFailure{error=it.message}}}){Text("Разморозить")}
                else OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={scope.launch{runCatching{manager.setUserStatus(user,"FROZEN")}.onSuccess{onChanged()}.onFailure{error=it.message}}}){Text("Заморозить")}
                if(user.status=="BLACKLISTED") OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={scope.launch{runCatching{manager.removeFromBlacklist(user)}.onSuccess{onChanged()}.onFailure{error=it.message}}}){Text("Убрать из blacklist")}
                else OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={scope.launch{runCatching{manager.blacklist(user,"OWNER blacklist")}.onSuccess{onChanged()}.onFailure{error=it.message}}}){Text("Добавить в blacklist")}
                OutlinedButton(modifier=Modifier.fillMaxWidth(),colors=ButtonDefaults.outlinedButtonColors(contentColor=MaterialTheme.colorScheme.error),onClick={confirmDelete=true}){Text("Удалить пользователя и ключ")}
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick=onDismiss){Text("Закрыть")} }
    )
    if(confirmDelete) AlertDialog(onDismissRequest={confirmDelete=false},title={Text("Удалить пользователя?")},text={Text("Профиль, устройство и использованный ключ будут удалены из Firebase. На телефоне пользователя сессия перестанет быть действительной при следующей синхронизации.")},confirmButton={Button(colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.error),onClick={scope.launch{runCatching{manager.deleteUser(user)}.onSuccess{confirmDelete=false;onChanged()}.onFailure{error=it.message}}}){Text("Удалить")}},dismissButton={TextButton(onClick={confirmDelete=false}){Text("Отмена")}})
}


@Composable
private fun TrainerBadge() {
    val accent=MaterialTheme.colorScheme.primary
    Surface(color=accent.copy(alpha=.10f), shape=RoundedCornerShape(6.dp), border=BorderStroke(1.dp,accent.copy(alpha=.55f))) {
        Text("ŠKOLITEL",Modifier.padding(horizontal=7.dp,vertical=2.dp),fontWeight=FontWeight.Bold,
            letterSpacing=1.sp,fontSize=10.sp,color=accent)
    }
}

@Composable
private fun ReturnByPin(manager: LicenseManager) {
    val scope=rememberCoroutineScope()
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp).imePadding(),verticalArrangement=Arrangement.Center) {
        Text("KurierX",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Black)
        Text("Приложение заблокировано. Введи PIN, чтобы вернуться в тот же аккаунт.",Modifier.padding(vertical=12.dp))
        OutlinedTextField(pin,{pin=pinDigits(it)},Modifier.fillMaxWidth(),singleLine=true,
            label={Text("PIN из 6 цифр")},visualTransformation=PasswordVisualTransformation(),
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.NumberPassword))
        error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
        Button({
            waiting=true
            scope.launch {
                runCatching { manager.unlock(pin) }.onFailure { error=it.message }
                pin=""
                waiting=false
            }
        },Modifier.fillMaxWidth().padding(top=16.dp),enabled=pin.length==6 && !waiting) { Text("Вернуться в аккаунт") }
    }
}
