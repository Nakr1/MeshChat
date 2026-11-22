package ru.sibsiu.meshchat.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.delay
import ru.sibsiu.meshchat.data.ContactRow
import ru.sibsiu.meshchat.data.MessageRow
import ru.sibsiu.meshchat.runtime.MeshRuntime
import ru.sibsiu.meshchat.transport.TransportStatus

private enum class Tab { PROFILE, CONTACTS, CHATS, LOG }

@Composable
fun MeshApp(vm: MeshViewModel) {
    var tab by remember { mutableStateOf(Tab.PROFILE) }
    var openChat by remember { mutableStateOf<Long?>(null) }

    val revision by vm.revision.collectAsState()
    val radioOn by vm.radioOn.collectAsState()
    val transport by vm.transportStatus.collectAsState()
    val transportMode by vm.transportMode.collectAsState()
    val log by vm.log.collectAsState()

    LaunchedEffect(Unit) {
        while (true) {
            delay(3_000)
            vm.tick()
        }
    }

    val chatId = openChat
    if (chatId != null) {
        ChatScreen(
            vm = vm,
            contactId = chatId,
            revision = revision,
            onBack = { openChat = null },
        )
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == Tab.PROFILE,
                    onClick = { tab = Tab.PROFILE },
                    icon = { Text("◉") },
                    label = { Text("Профиль") },
                )
                NavigationBarItem(
                    selected = tab == Tab.CONTACTS,
                    onClick = { tab = Tab.CONTACTS },
                    icon = { Text("QR") },
                    label = { Text("Контакты") },
                )
                NavigationBarItem(
                    selected = tab == Tab.CHATS,
                    onClick = { tab = Tab.CHATS },
                    icon = { Text("✉") },
                    label = { Text("Чаты") },
                )
                NavigationBarItem(
                    selected = tab == Tab.LOG,
                    onClick = { tab = Tab.LOG },
                    icon = { Text("≡") },
                    label = { Text("Журнал") },
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (tab) {
                Tab.PROFILE -> ProfileScreen(vm, radioOn, transport, transportMode, revision)
                Tab.CONTACTS -> ContactsScreen(vm, revision)
                Tab.CHATS -> ChatsScreen(vm, revision) { id -> openChat = id }
                Tab.LOG -> LogScreen(log)
            }
        }
    }
}

@Composable
private fun ProfileScreen(
    vm: MeshViewModel,
    radioOn: Boolean,
    transport: TransportStatus,
    mode: MeshRuntime.TransportMode,
    revision: Int,
) {
    val card = remember(revision) { vm.myCard() }
    val qr = remember(revision) { Qr.generate(vm.myQrPayload()) }
    var selfTest by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Профиль узла", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text("Node ID: ${card.nodeId}", fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        Text("Ed25519: ${Qr.fingerprint(card.ed25519Public)}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        Text("X25519: ${Qr.fingerprint(card.x25519Public)}", fontFamily = FontFamily.Monospace, fontSize = 11.sp)

        Spacer(Modifier.height(16.dp))
        Text("QR-код моего публичного ключа", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        val bitmap = qr
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "QR-код публичного ключа",
                modifier = Modifier.size(220.dp),
            )
        } else {
            Text("Не удалось построить QR-код")
        }

        Spacer(Modifier.height(10.dp))
        val context = LocalContext.current
        var showCode by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { showCode = !showCode }) {
                Text(if (showCode) "Скрыть код" else "Показать код текстом")
            }
            Button(onClick = {
                val clipboard =
                    context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("MeshChat", vm.myQrPayload()))
                Toast.makeText(context, "Код контакта скопирован", Toast.LENGTH_SHORT).show()
            }) {
                Text("Копировать")
            }
        }
        if (showCode) {
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Text(
                    vm.myQrPayload(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Эту строку вводят в поле «Код контакта» на устройстве собеседника.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = radioOn, onCheckedChange = { vm.toggleRadio() })
            Spacer(Modifier.width(12.dp))
            Column {
                Text(if (radioOn) "Радиомодули включены" else "Радиомодули выключены")
                Text(
                    if (mode == MeshRuntime.TransportMode.BLE)
                        "Режим: BLE-обнаружение + RFCOMM, без сервисов Google"
                    else
                        "Режим: локальная сеть Wi-Fi / хотспот (TCP)",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Spacer(Modifier.height(8.dp))
        LinkDiagnostics(radioOn, transport, context)
        Spacer(Modifier.height(8.dp))
        Text("Канал связи", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { vm.setTransportMode(MeshRuntime.TransportMode.BLE) },
            ) {
                Text(if (mode == MeshRuntime.TransportMode.BLE) "● BLE" else "BLE")
            }
            OutlinedButton(
                onClick = { vm.setTransportMode(MeshRuntime.TransportMode.LAN) },
            ) {
                Text(if (mode == MeshRuntime.TransportMode.LAN) "● Wi-Fi / TCP" else "Wi-Fi / TCP")
            }
        }
        Text(
            "«BLE» — автономный режим: Bluetooth LE ищет узлы, RFCOMM передаёт данные, " +
                "сервисы Google не используются. «Wi-Fi / TCP» — резервный канал по локальной сети.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (mode == MeshRuntime.TransportMode.LAN) {
            Spacer(Modifier.height(6.dp))
            var peerAddress by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = peerAddress,
                    onValueChange = { peerAddress = it },
                    label = { Text("IP собеседника:45789") },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { vm.connectLanPeer(peerAddress) }) {
                    Text("Соединить")
                }
            }
            Text(
                "Если узлы не находит автоматически — введите IP собеседника " +
                    "(Настройки Wi-Fi → текущая сеть). Порт по умолчанию 45789.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { vm.restartRadio() }) {
            Text("Перезапустить радио")
        }

        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = { selfTest = vm.selfTest() }) {
            Text("Самопроверка криптоядра")
        }
        selfTest?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}

@Composable
private fun LinkDiagnostics(radioOn: Boolean, status: TransportStatus, context: Context) {
    val missing = missingPermissions(context)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Диагностика связи", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            DiagRow(
                "Разрешения",
                if (missing.isEmpty()) "выданы" else "нет: ${missing.joinToString(", ")}",
            )
            DiagRow("Bluetooth", status.bluetooth)
            DiagRow("Геолокация", status.location)
            DiagRow("Интернет", status.network)
            DiagRow("Оповещение о себе", if (radioOn) status.advertising else "выключено")
            DiagRow("Поиск узлов", if (radioOn) status.discovering else "выключено")
            DiagRow("Найдено в эфире", status.discovered.toString())
            DiagRow("Установлено соединений", status.connected.toString())
            status.lastError?.let { DiagRow("Последняя ошибка", it) }

            if (radioOn && status.connected == 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Соединений нет — сообщения копятся в очереди Store-and-Forward " +
                        "и уйдут автоматически, как только связь появится.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodySmall)
}

private fun missingPermissions(context: Context): List<String> {
    val required = buildList {
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
    return required
        .filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        .map { it.substringAfterLast('.') }
}

@Composable
private fun ContactsScreen(vm: MeshViewModel, revision: Int) {
    var manualCode by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val scanner = remember {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        GmsBarcodeScanning.getClient(context, options)
    }

    val contacts = remember(revision) { vm.contacts() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Text("Добавление собеседника", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            scanner.startScan()
                .addOnSuccessListener { barcode: Barcode ->
                    val raw = barcode.rawValue
                    message = if (raw.isNullOrBlank()) {
                        "QR-код не содержит данных"
                    } else {
                        val card = vm.addContactFromQr(raw)
                        if (card == null) {
                            "Это не код MeshChat"
                        } else {
                            "Контакт добавлен: ${card.displayName}"
                        }
                    }
                }
                .addOnCanceledListener { message = "Сканирование отменено" }
                .addOnFailureListener { e ->
                    message = "Сканер недоступен: ${e.message}. Введите код вручную."
                }
        }) {
            Text("Сканировать QR-код камерой")
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Если камера недоступна, код можно скопировать на вкладке «Профиль» " +
                "(кнопка «Показать код текстом») и вставить ниже.",
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = manualCode,
            onValueChange = { manualCode = it },
            label = { Text("Код контакта вручную (MESH1:…)") },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            val card = vm.addContactFromQr(manualCode)
            message = if (card == null) "Код не распознан" else "Контакт добавлен: ${card.displayName}"
            if (card != null) manualCode = ""
        }) {
            Text("Добавить по коду")
        }
        message?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }

        Spacer(Modifier.height(20.dp))
        Text("Адресная книга (${contacts.size})", style = MaterialTheme.typography.titleMedium)
        contacts.forEach { contact ->
            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(contact.displayName, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Node ID: ${contact.nodeId}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                    Text(
                        "Отпечаток: ${Qr.fingerprint(contact.ed25519Public)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatsScreen(vm: MeshViewModel, revision: Int, onOpen: (Long) -> Unit) {
    val contacts = remember(revision) { vm.contacts() }
    val lastMessages = remember(revision) { vm.lastMessages() }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Чаты (${contacts.size})", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        if (contacts.isEmpty()) {
            Text("Пока нет собеседников. Добавьте контакт по QR-коду на вкладке «Контакты».")
            return@Column
        }
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(contacts, key = { it.contactId }) { contact ->
                ChatRow(contact, lastMessages[contact.contactId]) { onOpen(contact.contactId) }
            }
        }
    }
}

@Composable
private fun ChatRow(contact: ContactRow, last: MessageRow?, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(contact.displayName, style = MaterialTheme.typography.bodyLarge)
                if (last != null) {
                    Text(statusLabel(last.status), style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(
                last?.text ?: "Нет сообщений",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ChatScreen(
    vm: MeshViewModel,
    contactId: Long,
    revision: Int,
    onBack: () -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val contacts = remember(revision) { vm.contacts() }
    val contact = contacts.firstOrNull { it.contactId == contactId }
    val history = remember(revision) { vm.history(contactId) }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Назад") }
            Column {
                Text(
                    contact?.displayName ?: "Диалог",
                    style = MaterialTheme.typography.titleMedium,
                )
                contact?.let {
                    Text(
                        "Ключ: ${Qr.fingerprint(it.ed25519Public)} · Ed25519 / AES-GCM",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(history, key = { it.messageId }) { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text(row.text)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                if (row.direction == "OUTGOING") "исходящее" else "входящее",
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(statusLabel(row.status), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                label = { Text("Сообщение") },
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                if (draft.isNotBlank()) {
                    vm.sendText(contactId, draft)
                    draft = ""
                }
            }) {
                Text("➤")
            }
        }
    }
}

@Composable
private fun LogScreen(log: List<String>) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Журнал событий", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        LazyColumn {
            items(log.asReversed()) { line ->
                Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
        }
    }
}

private fun statusLabel(status: String): String = when (status) {
    "QUEUED" -> "В очереди"
    "SENT" -> "Передано ретранслятору"
    "DELIVERED" -> "Доставлено"
    "FAILED" -> "Не доставлено"
    else -> status
}
