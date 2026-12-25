package cz.courierledger.training

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import cz.courierledger.security.PinManager
import kotlinx.coroutines.*

@Composable
internal fun TrainingPin(title: String, cancel:()->Unit, verified:()->Unit) {
    val context=LocalContext.current
    val manager=remember { PinManager(context.applicationContext) }
    val creating=remember { !manager.hasPin() }
    val scope=rememberCoroutineScope()
    val focus=remember { FocusRequester() }
    val again=remember { FocusRequester() }
    var pin by remember { mutableStateOf("") }
    var second by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val canSubmit = !busy && pin.length==6 && (!creating || second.length==6)

    fun submit() {
        if (!canSubmit) return
        if (creating && pin!=second) {
            second=""
            message="PIN не совпадают"
            again.requestFocus()
            return
        }
        val value=pin
        pin=""
        second=""
        busy=true
        scope.launch {
            try {
                val ok=withContext(Dispatchers.Default) {
                    if (creating && !manager.hasPin()) { manager.setPin(value); true }
                    else manager.verify(value)
                }
                if (ok) verified()
                else { message="Неверный PIN"; delay(900) }
            } catch (e: CancellationException) {
                throw e
            } catch (_:Exception) {
                message="Не удалось проверить PIN. Попробуй ещё раз."
            } finally { busy=false }
        }
    }

    AlertDialog(
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        onDismissRequest={ if (!busy) cancel() },
        title={ Text(title) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                KText(if (creating) "Создай и повтори PIN KurierX из шести цифр. Он также открывает расширенный режим."
                    else "Введи шестизначный PIN KurierX для расширенного режима.")
                OutlinedTextField(pin,{ input ->
                    pin=input.filter { it in '0'..'9' }.take(6)
                    message=""
                    if (creating && pin.length==6) again.requestFocus()
                },modifier=Modifier.fillMaxWidth().focusRequester(focus),singleLine=true,
                    readOnly=busy,label={ Text(if (creating) "Новый PIN" else "PIN") },
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword,
                        imeAction=if (creating) ImeAction.Next else ImeAction.Done),
                    visualTransformation=PasswordVisualTransformation())
                if (creating) OutlinedTextField(second,{ input ->
                    second=input.filter { it in '0'..'9' }.take(6)
                    message=""
                },modifier=Modifier.fillMaxWidth().focusRequester(again),singleLine=true,readOnly=busy,
                    label={ Text("Повтори PIN") },
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword,imeAction=ImeAction.Done),
                    visualTransformation=PasswordVisualTransformation())
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotEmpty()) KText(message,MaterialTheme.colorScheme.error)
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        confirmButton={ Button(onClick=::submit,enabled=canSubmit) { Text(if (creating) "Создать PIN" else "Продолжить") } },
        dismissButton={ TextButton(onClick=cancel,enabled=!busy) { Text("Отмена") } }
    )
}

@Composable
internal fun ExamDialog(row: Session, store: TrainingStore, close:()->Unit) {
    var exit by remember { mutableStateOf(false) }
    var submit by remember { mutableStateOf(false) }
    Dialog(onDismissRequest={ exit=true },
        properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=false,
            securePolicy=SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize(),color=dark) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=16.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        KLabel("KURIERX    /    ČEŠTINA  A2",orange)
                        Text("Varianta ${row.variant}",fontWeight=FontWeight.Bold,fontSize=20.sp)
                    }
                    TextButton(onClick={ exit=true }) {
                        Icon(Icons.Rounded.Lock,null,Modifier.size(16.dp))
                        Text("  Školitel")
                    }
                }
                if (store.localError) KText("Odpovědi se nemusí uložit. Zavolejte školitele.",orange)
                if (row.score!=null) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.CheckCircle,null,Modifier.size(58.dp),mint)
                        Spacer(Modifier.height(16.dp))
                        KLabel("VÝSLEDEK",mint)
                        Text("${row.score} / 20",fontWeight=FontWeight.Black,fontSize=46.sp,lineHeight=60.sp)
                        Text("${row.score*5} %",fontWeight=FontWeight.Bold,fontSize=22.sp)
                        Spacer(Modifier.height(18.dp))
                        KText("Děkujeme. Vraťte telefon školiteli.")
                    }
                    KButton("Předat školiteli",Icons.Rounded.Lock) { exit=true }
                    Spacer(Modifier.height(16.dp))
                } else {
                    val questions=remember(row.variant) { CzechExam.variant(requireNotNull(row.variant)) }
                    val missing=row.answers.indexOfFirst { it.isBlank() }
                    val list=rememberLazyListState(initialFirstVisibleItemIndex=if (missing>0) missing+1 else 0)
                    val scope=rememberCoroutineScope()
                    val focus=LocalFocusManager.current
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        KLabel("ODPOVĚDI",gray)
                        KLabel("${row.progress} / 20",mint)
                    }
                    LinearProgressIndicator(progress={ row.progress/20f },
                        modifier=Modifier.fillMaxWidth().padding(top=6.dp,bottom=8.dp).height(5.dp).clip(CircleShape),
                        color=mint,trackColor=outline)
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=list,verticalArrangement=Arrangement.spacedBy(14.dp),
                        contentPadding=PaddingValues(vertical=8.dp)) {
                        item { KText("Vyberte vždy jednu odpověď. U otázek 18–20 napište krátkou odpověď česky. Můžete psát bez háčků a čárek.") }
                        itemsIndexed(questions,key={ index,_-> index }) { index,question ->
                            Prompt(index,question,row.answers[index]) { answer ->
                                val current=store.entries[row.id]
                                if (current?.variant != null && current.variant == row.variant && current.score == null)
                                    store.put(current.answer(index,answer))
                            }
                        }
                    }
                    Box(Modifier.padding(vertical=10.dp)) {
                        if (missing>=0) KButton("Další otázka bez odpovědi · ${missing+1}",Icons.Rounded.ArrowForward) {
                            focus.clearFocus()
                            scope.launch { list.animateScrollToItem(missing+1) }
                        }
                        else KButton("Odevzdat test",Icons.Rounded.Check) { focus.clearFocus(); submit=true }
                    }
                }
            }
        }
        if (submit && row.score==null) AlertDialog(
            onDismissRequest={ submit=false },
            title={ Text("Odevzdat test?") },
            text={ Text("Po odevzdání už nemůžete změnit odpovědi.") },
            confirmButton={ Button(onClick={
                val current=store.entries[row.id]
                if (current?.variant != null && current.variant == row.variant &&
                    current.score == null && current.progress == 20) store.put(current.submit())
                submit=false
            }) { Text("Odevzdat") } },
            dismissButton={ TextButton(onClick={ submit=false }) { Text("Zpět") } }
        )
        if (exit) TrainingPin(if (row.score!=null) "К результатам" else "Приостановить тест",
            cancel={ exit=false },verified={ exit=false; close() })
    }
}

@Composable
private fun Prompt(index:Int, question:Question, answer:String, change:(String)->Unit) {
    val tone=when(question.level) {
        Level.EASY -> mint
        Level.MEDIUM -> sky
        Level.OPEN -> orange
    }
    TrainingCard(tone=if (answer.isNotBlank()) tone.copy(alpha=.45f) else outline) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).background(tone.copy(alpha=.12f),smallCorners),contentAlignment=Alignment.Center) {
                Text((index+1).toString().padStart(2,'0'),color=tone,fontWeight=FontWeight.Black,fontSize=15.sp)
            }
            Box(Modifier.weight(1f)) { KLabel(question.level.title,tone) }
            if (answer.isNotBlank()) Icon(Icons.Rounded.Check,"Vyplněno",Modifier.size(19.dp),tone)
        }
        Text(question.prompt,fontWeight=FontWeight.SemiBold,fontSize=17.sp,lineHeight=24.sp)
        if (question.level==Level.OPEN) {
            OutlinedTextField(answer,change,Modifier.fillMaxWidth(),label={ Text("Vaše odpověď") },
                minLines=2,maxLines=4,shape=smallCorners)
        } else {
            Column(Modifier.selectableGroup(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                question.choices.forEachIndexed { pos,label ->
                    val selected=answer==label
                    val fill=if (selected) tone.copy(alpha=.10f) else dark.copy(alpha=.65f)
                    Row(Modifier.fillMaxWidth().clip(smallCorners).background(fill)
                        .border(1.dp,if (selected) tone else outline,smallCorners)
                        .selectable(selected=selected,role=Role.RadioButton,onClick={ change(label) })
                        .heightIn(min=52.dp).padding(horizontal=12.dp,vertical=10.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(25.dp).background(if (selected) tone else outline,CircleShape),
                            contentAlignment=Alignment.Center) {
                            Text(('A'+pos).toString(),fontSize=12.sp,color=if (selected) dark else gray,fontWeight=FontWeight.Bold)
                        }
                        Text(label,Modifier.weight(1f),fontSize=15.sp,lineHeight=21.sp,
                            color=if (selected) tone else Color.White)
                    }
                }
            }
        }
    }
}
