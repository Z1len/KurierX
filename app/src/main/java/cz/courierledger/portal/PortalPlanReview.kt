package cz.courierledger.portal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun PortalPlanReview(
    blocks: List<PortalPlan.Block>, working: Boolean, canSave: Boolean,
    discard: () -> Unit, save: (List<PortalPlan.Block>) -> Unit
) {
    val day = remember { DateTimeFormatter.ofPattern("dd.MM.yyyy") }
    val conflicts = remember(blocks) {
        blocks.groupBy { it.date to it.startMinutes }.filterValues { it.size > 1 }.keys
    }
    var selected by remember(blocks) {
        mutableStateOf(blocks.filterNot { (it.date to it.startMinutes) in conflicts }.toSet())
    }
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surface) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Moje bloky", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Выбрано блоков: ${selected.size} из ${blocks.size} · Колец: ${selected.sumOf { it.rings }}")
            Text("Сравните даты, время, склад и кольца с порталом. Неразборчивые дни могут отсутствовать. Снимите отметки с ошибок.",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            if (conflicts.isNotEmpty()) Text("На одно время прочитаны разные блоки. Выберите верный вариант.",
                color = colors.error)
            for (block in blocks) {
                val slot = block.date to block.startMinutes
                val warehouse = when (block.warehouse) {
                    "CH" -> "Chrášťany"
                    "L" -> "Liboc"
                    "HP" -> "Horní Počernice"
                    else -> block.warehouse
                }
                val time = "%02d:%02d".format(Locale.ROOT, block.startMinutes / 60, block.startMinutes % 60)
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .toggleable(block in selected, enabled = !working, role = Role.Checkbox,
                        onValueChange = { check ->
                            selected = if (check) selected.filterNot { (it.date to it.startMinutes) == slot }.toSet() + block
                                else selected - block
                        }), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${block.date.format(day)}  ·  $time", fontWeight = FontWeight.SemiBold)
                        Text("$warehouse  ·  Колец: ${block.rings}", style = MaterialTheme.typography.bodyMedium,
                            color = if (slot in conflicts) colors.error else colors.onSurfaceVariant)
                    }
                    Checkbox(checked = block in selected, onCheckedChange = null)
                }
            }
            Text("Повторы пропустим. Существующие блоки и закрытые смены останутся без изменений.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (canSave) Button(onClick = { save(blocks.filter { it in selected }) },
                enabled = selected.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) {
                Text("Добавить в календарь")
            }
            TextButton(onClick = discard, enabled = !working) { Text("Отбросить график") }
        }
    }
}
