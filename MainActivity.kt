package com.example.dtek

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.dtek.model.Address
import com.example.dtek.model.IAddressService
import com.example.dtek.model.ScheduleResult
import com.example.dtek.model.ViewControl
import com.example.dtek.ui.theme.AddressCard
import com.example.dtek.ui.theme.AutoCompleteDialog
import com.example.dtek.ui.theme.DtekTheme
import com.example.dtek.work.PowerService
import com.example.dtek.work.PowerWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        scheduleChecks()
        ContextCompat.startForegroundService(this, Intent(this, PowerService::class.java))
        ViewControl.prepareForRequest()
        readAddresses()
        setContent {
            DtekTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    Greeting("DETEK")
                }
            }
        }
    }

    // Запасна фонова перевірка раз на 15 хвилин (на випадок, якщо сервіс зупинять)
    private fun scheduleChecks() {
        val request = PeriodicWorkRequestBuilder<PowerWorker>(15, TimeUnit.MINUTES)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "power_check", ExistingPeriodicWorkPolicy.KEEP, request
        )
    }

    private fun readAddresses() {
        val app = applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            IAddressService.get().readAddresses(app)
        }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    val service = IAddressService.get()
    val addressList by service.getAddresses().collectAsState()
    val statuses by service.getStatuses().collectAsState()
    val lastError by ViewControl.lastError.collectAsState()
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }
    var showError by remember { mutableStateOf(false) }
    var scheduleFor by remember { mutableStateOf<Address?>(null) }

    // Оновлення стану світла: при зміні списку адрес і далі кожні 5 хвилин
    LaunchedEffect(addressList) {
        while (true) {
            service.refreshStatuses()
            delay(5 * 60 * 1000L)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp)) {
            items(addressList) { address ->
                AddressCard(
                    address = address,
                    status = statuses[address],
                    onAddressClicked = { scheduleFor = address },
                    onAddressDeleted = { service.removeAddress(context, address) },
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }

        // Кнопка останньої помилки (ліворуч унизу)
        FloatingActionButton(
            shape = CircleShape,
            containerColor = if (lastError != null) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.align(Alignment.BottomStart).padding(16.dp),
            onClick = { showError = true }
        ) {
            Icon(Icons.Filled.Warning, "Остання помилка")
        }

        FloatingActionButton(
            shape = CircleShape,
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            onClick = { showDialog = true }
        ) {
            Icon(Icons.Filled.Add, "Floating Action Button")
        }

        if (showDialog) {
            AddDialog(
                onDismissRequest = { showDialog = false },
                onConfirmation = { address ->
                    service.addAddress(context, address)
                    showDialog = false
                }
            )
        }
    }

    scheduleFor?.let { address ->
        ScheduleDialog(address = address, onDismiss = { scheduleFor = null })
    }

    if (showError) {
        ErrorDialog(
            text = lastError,
            onClear = {
                ViewControl.lastError.value = null
                showError = false
            },
            onDismiss = { showError = false }
        )
    }
}

// ---------- Вікно останньої помилки ----------

@Composable
private fun ErrorDialog(text: String?, onClear: () -> Unit, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.7f),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Остання помилка", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    SelectionContainer {
                        Text(text ?: "Помилок поки не було.", fontSize = 13.sp)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (text != null) {
                        TextButton(onClick = onClear) { Text("Очистити") }
                    }
                    TextButton(onClick = onDismiss) { Text("OK") }
                }
            }
        }
    }
}

// ---------- Вікно з графіком адреси ----------

private val ColorOn = Color(0xFF2E7D32)
private val ColorOff = Color(0xFFC62828)
private val ColorMaybe = Color(0xFFF9A825)

private fun slotColor(state: Int): Color = when (state) {
    1 -> ColorOff
    2 -> ColorMaybe
    else -> ColorOn
}

@Composable
fun ScheduleDialog(address: Address, onDismiss: () -> Unit) {
    val service = IAddressService.get()
    var result by remember(address) { mutableStateOf<ScheduleResult?>(null) }
    LaunchedEffect(address) { result = service.loadSchedule(address) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.85f),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = listOf(address.street, address.num)
                        .filter { it.isNotEmpty() }.joinToString(", "),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    ScheduleContent(result)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("Закрити") }
                }
            }
        }
    }
}

@Composable
private fun ScheduleContent(result: ScheduleResult?) {
    if (result == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text("Завантаження…")
        }
        return
    }
    val schedule = result.schedule
    if (schedule == null) {
        Text(
            "Не вдалося отримати графік. Деталі в кнопці помилки (⚠) внизу ліворуч.\n\n" +
                (result.error ?: "")
        )
        return
    }

    if (schedule.emergency != null) {
        Text(schedule.emergency, color = ColorOff, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(8.dp))
    }
    if (schedule.queues.isEmpty()) {
        Text("Для цього будинку не визначено чергу відключень.")
        return
    }
    Text("Черги: " + schedule.queues.joinToString(", "), fontSize = 14.sp)

    schedule.days.forEach { day ->
        Spacer(modifier = Modifier.height(14.dp))
        Text(day.title, fontWeight = FontWeight.Bold)
        if (day.queues.isEmpty()) {
            Text("Немає даних на цей день.", fontSize = 13.sp)
        }
        day.queues.forEach { q ->
            Spacer(modifier = Modifier.height(6.dp))
            Text("Черга ${q.queue}", fontSize = 13.sp)
            ScheduleBar(q.slots, if (day.isToday) schedule.nowSlot else null)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                listOf("0", "6", "12", "18", "24").forEach { Text(it, fontSize = 10.sp) }
            }
            Text(q.text, fontSize = 12.sp)
        }
    }

    Spacer(modifier = Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        LegendItem(ColorOn, "є світло")
        Spacer(modifier = Modifier.width(12.dp))
        LegendItem(ColorOff, "немає")
        Spacer(modifier = Modifier.width(12.dp))
        LegendItem(ColorMaybe, "можливо")
    }
}

@Composable
private fun ScheduleBar(slots: IntArray, nowSlot: Int?) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(20.dp)
            .clip(RoundedCornerShape(4.dp))
    ) {
        val w = size.width / 48f
        for (i in 0 until 48) {
            drawRect(
                color = slotColor(slots[i]),
                topLeft = Offset(i * w, 0f),
                size = Size(w + 0.6f, size.height)
            )
        }
        if (nowSlot != null) {
            val x = (nowSlot + 0.5f) * w
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 6f)
            drawLine(Color.Black, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
        }
    }
}

@Composable
private fun LegendItem(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(10.dp).background(color, CircleShape))
        Spacer(modifier = Modifier.width(4.dp))
        Text(label, fontSize = 12.sp)
    }
}

// ---------- Додавання адреси ----------

private enum class Picker { CITY, STREET, BUILDING }

@Composable
fun AddDialog(
    onDismissRequest: () -> Unit,
    onConfirmation: (Address) -> Unit,
    modifier: Modifier = Modifier
) {
    val service = IAddressService.get()
    val scope = rememberCoroutineScope()
    var city by remember { mutableStateOf("") }
    var street by remember { mutableStateOf("") }
    var building by remember { mutableStateOf("") }
    var buildings by remember { mutableStateOf<List<String>>(emptyList()) }
    var picker by remember { mutableStateOf<Picker?>(null) }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            modifier = modifier.fillMaxWidth(0.95f),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                PickerRow("Місто", city, true) { picker = Picker.CITY }
                PickerRow("Вулиця", street, city.isNotEmpty()) { picker = Picker.STREET }
                PickerRow("Будинок", building, street.isNotEmpty()) { picker = Picker.BUILDING }
                AddDialogButtons(
                    modifier = Modifier.fillMaxWidth(),
                    confirmEnabled = city.isNotEmpty() && street.isNotEmpty() && building.isNotEmpty(),
                    onDismissRequest = onDismissRequest,
                    onConfirmation = {
                        onConfirmation(Address(city = city, street = street, num = building))
                    }
                )
            }
        }
    }

    when (picker) {
        Picker.CITY -> AutoCompleteDialog(
            title = "Місто",
            list = service.getCities(),
            initial = city,
            onSelected = { value ->
                if (value != city) { street = ""; building = ""; buildings = emptyList() }
                city = value
                picker = null
            },
            onDismiss = { picker = null }
        )
        Picker.STREET -> AutoCompleteDialog(
            title = "Вулиця",
            list = service.getStreets(city),
            initial = street,
            onSelected = { value ->
                street = value
                building = ""
                buildings = emptyList()
                picker = null
                scope.launch { buildings = service.getBuildings(city, value) }
            },
            onDismiss = { picker = null }
        )
        Picker.BUILDING -> AutoCompleteDialog(
            title = "Будинок",
            list = buildings,
            initial = building,
            onSelected = { value -> building = value; picker = null },
            onDismiss = { picker = null }
        )
        null -> Unit
    }
}

@Composable
fun AddDialogButtons(
    modifier: Modifier,
    onDismissRequest: () -> Unit,
    onConfirmation: () -> Unit,
    confirmEnabled: Boolean = true
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = onDismissRequest, modifier = Modifier.padding(8.dp)) {
            Text("Скасувати")
        }
        TextButton(onClick = onConfirmation, enabled = confirmEnabled, modifier = Modifier.padding(8.dp)) {
            Text("Додати")
        }
    }
}

@Composable
private fun PickerRow(label: String, value: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Text(
            text = if (value.isEmpty()) label else "$label: $value",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    DtekTheme { Greeting("Android") }
}
