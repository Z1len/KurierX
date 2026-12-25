package cz.courierledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cz.courierledger.db.RateRuleEntity
import cz.courierledger.domain.CourierRepository
import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.coroutines.launch

@Composable
internal fun RateSettings(repo: CourierRepository) {
    val day = LocalDate.now().toString()
    val scope = rememberCoroutineScope()
    var normal by remember { mutableStateOf("") }
    var high by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    fun show(amount: Long) = BigDecimal.valueOf(amount,2).stripTrailingZeros().toPlainString()
    fun read(text: String): Long? = runCatching {
        BigDecimal(text.replace(',','.')).movePointRight(2).longValueExact()
    }.getOrNull()?.takeIf { it in 1..999999L }
    LaunchedEffect(day) {
        try {
            val existing = repo.dao.rateFor(day)
            normal = show(existing?.mondayThursdayHellers ?: 5000L)
            high = show(existing?.fridaySundayHellers ?: 8000L)
            ready = true
        } catch (_: Exception) { message = "Не удалось загрузить тарифы" }
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Ставка за заказ, Kč", fontWeight = FontWeight.Bold)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                val keyboard = KeyboardOptions(keyboardType=KeyboardType.Decimal)
                OutlinedTextField(normal, { normal = it.take(7); message = "" }, singleLine=true,
                    label={ Text("Пн — чт") }, keyboardOptions=keyboard, modifier=Modifier.weight(1f), enabled=ready)
                OutlinedTextField(high, { high = it.take(7); message = "" }, singleLine=true,
                    label={ Text("Пт — вс") }, keyboardOptions=keyboard, modifier=Modifier.weight(1f), enabled=ready)
            }
            Text("Region · 2 кольца и 250 Kč за трассу", style=MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick={ confirm = true }, enabled=ready && read(normal)!=null && read(high)!=null) {
                Text("Применить с сегодняшнего дня")
            }
            if (message.isNotBlank()) Text(message)
        }
    }
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Изменить ставки?")},
        text={Text("Все трассы с $day будут рассчитаны по ставкам $normal и $high Kč. Более ранние даты сохранят прежние ставки.")},
        confirmButton={ Button(onClick={
            confirm=false
            ready=false
            scope.launch {
                try {
                    repo.dao.insertRateRule(RateRuleEntity(startDate=day,endDate="9999-12-31",
                        mondayThursdayHellers=requireNotNull(read(normal)),fridaySundayHellers=requireNotNull(read(high)),
                        priority=100))
                    message = "Ставки сохранены"
                } catch (_: Exception) { message = "Не удалось сохранить ставки" }
                finally { ready=true }
            }
        }) { Text("Сохранить") } },
        dismissButton={TextButton(onClick={confirm=false}) { Text("Назад") }})
}
