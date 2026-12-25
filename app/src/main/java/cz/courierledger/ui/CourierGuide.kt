package cz.courierledger.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.courierledger.R
import kotlinx.coroutines.launch

private val guideInk = Color(0xFF0B0D11)
private val guidePanel = Color(0xFF191C22)
private val guideLine = Color(0xFF343A43)
private val guideHint = Color(0xFFAFBAC8)
private val guideMint = Color(0xFF65F2C2)
private val guideOrange = Color(0xFFFF8049)
private val guideShape = RoundedCornerShape(18.dp)

// Original screenshot coordinates in a fixed 816 x 1760 Android viewport.
// Only stable sections of the synthetic screens are shown. In particular,
// don't show a stale customer row above the in-route navigation buttons.
private enum class Snapshot(val resource:Int, val minY:Int=48, val maxY:Int=1760) {
    HOME(R.drawable.guide_home),
    ROUTE(R.drawable.guide_route),
    ADDRESS(R.drawable.guide_address,280),
    NAV(R.drawable.guide_active,1458)
}
private enum class PointFrom { TOP, BOTTOM }
private data class GuideStep(
    val section:String, val title:String,
    val image:Snapshot, val start:Int, val end:Int,
    val box:Rect, val from:PointFrom,
    val first:String, val second:String, val tip:String
)

private val guideSteps = listOf(
    GuideStep("СМЕНА","Загрузи график",Snapshot.HOME,54,554,
        Rect(690f,88f,782f,175f),PointFrom.BOTTOM,
        "На экране «Смена» нажми календарь справа вверху. Выбери «Импорт скриншота» или «Камера».",
        "Проверь месяц, дни, время начала, склад и число колец. Нажми «Сохранить график за месяц».",
        "Новый импорт заменяет план выбранного месяца. Сверь все блоки до сохранения."),
    GuideStep("СМЕНА","Встань в очередь",Snapshot.HOME,1260,1760,
        Rect(16f,1629f,149f,1748f),PointFrom.TOP,
        "Когда встанешь в очередь Rohlík, открой «Смена». Пролистай вниз и нажми «Встать в очередь».",
        "Сверь время старта и склад. Если ещё нет графика, выбери «Задать план вручную».",
        "На один рабочий день достаточно одной смены. Новую трассу открывай для каждого выезда."),
    GuideStep("ЗАГРУЗКА","Считай число заказов",Snapshot.HOME,1280,1760,
        Rect(177f,1629f,313f,1748f),PointFrom.TOP,
        "После загрузки машины нажми «Трасса» и «Считать счётчик». Покажи ячейку Zbýv. zakázek и число под ней до первой доставки.",
        "Сравни число на двух телефонах. Выбери тип трассы и склад, затем нажми «К списку клиентов».",
        "Если камера не видит число, введи его вручную. Не используй количество уже пройденных колец."),
    GuideStep("СКАНЕР","Пролистай клиентов",Snapshot.HOME,422,954,
        Rect(48f,659f,767f,788f),PointFrom.TOP,
        "Нажми «Сканировать список». Помести в кадр имя, адрес с номером дома и всю строку Tašky. Дождись зелёной рамки.",
        "Листай, оставляя в кадре одну знакомую карточку. Если вышел из сканера, вернись через выделенную кнопку в «Смене».",
        "Жёлтая рамка указывает на блик. Чуть поверни рабочий телефон. Для фокусировки коснись текста."),
    GuideStep("СКАНЕР","Исправь пропуски",Snapshot.HOME,527,1035,
        Rect(48f,789f,450f,891f),PointFrom.BOTTOM,
        "Нажми «Изменить клиентов» в «Смене». Сверь имя, пакеты, этаж, чаевые и адрес. Нажми на строку для исправления.",
        "В Tašky смотри на последнюю скобку. Например, A(3) · C(3) · F(0) · (6) означает 6 пакетов.",
        "«Похож на №…» означает, что повтор пока не добавлен. Покажи обе карточки вместе, если это разные заказы."),
    GuideStep("ПЛАН","Проверь порядок",Snapshot.ROUTE,1220,1760,
        Rect(26f,1480f,342f,1611f),PointFrom.TOP,
        "На обзоре трассы нажми «Адреса». Во вкладке «Все» сравни порядок с рабочим телефоном.",
        "До выезда стрелки у строки двигают заказ на одно место. Средняя кнопка позволяет ввести нужную позицию в длинном списке.",
        "«Совпадения» показывает повторяющиеся адреса. Две отдельные доставки по одному адресу считаются раздельно."),
    GuideStep("ПЛАН","Найди сложные адреса",Snapshot.ROUTE,706,1266,
        Rect(29f,916f,788f,1035f),PointFrom.TOP,
        "Нажми «Сложные адреса». Открой интересующую строку или коснись красной точки на карте.",
        "Посмотри, есть ли лифт, далеко ли идти и где оставить машину. Для исправления данных заказа нажми карандаш в карточке.",
        "После возврата из карточки список останется на том же месте."),
    GuideStep("АДРЕСА","Добавь вход и парковку",Snapshot.ADDRESS,282,870,
        Rect(31f,736f,544f,816f),PointFrom.TOP,
        "В карточке выбери «Добавить вход или парковку». На большой карте зажми точное место.",
        "Укажи тип точки. Сохрани её у себя или опубликуй для курьеров. Для ещё одной парковки повтори действие.",
        "Стрелка возле точки открывает навигатор. Карандаш позволяет передвинуть или удалить свою точку."),
    GuideStep("АДРЕСА","Оставь метку",Snapshot.ADDRESS,1206,1760,
        Rect(25f,1480f,357f,1611f),PointFrom.TOP,
        "Нажми «Метка». Выбери всё, что пригодится при следующем визите, например «Нет лифта» и «Далеко пешком».",
        "Добавь личную заметку или опубликуй выбранные метки для курьеров. Для правки нажми «Изменить».",
        "Общие метки относятся к дому. В личных заметках удобно хранить собственные подсказки."),
    GuideStep("ВЫЕЗД","Начни трассу",Snapshot.ROUTE,1190,1760,
        Rect(342f,1480f,791f,1611f),PointFrom.TOP,
        "Сверь количество заказов и пакетов под картой. Если нужно, поправь тип кольца и склад через «Изменить план и склад».",
        "Перед выездом нажми «Начать трассу». Текущая точка на карте получит цветную обводку.",
        "Если случайно закрыл экран, открой «Смена» и «Вернуться к трассе». Повторно сканировать клиентов не нужно."),
    GuideStep("В ПУТИ","Выбери доставку",Snapshot.NAV,1458,1760,
        Rect(354f,1481f,793f,1611f),PointFrom.BOTTOM,
        "Открой нужный номер на карте. Нажми «Сделать текущей точкой», а затем «В навигатор».",
        "Если курьеры указали парковку, кнопку «К парковке» найдёшь в карточке адреса. После доставки нажми «Далее».",
        "Кнопка «Далее» меняет выбранный адрес. Окончательная сверка заказов проходит по истории."),
    GuideStep("FUELFINDER","Найди АЗС по пути",Snapshot.ROUTE,908,1450,
        Rect(27f,1131f,788f,1257f),PointFrom.BOTTOM,
        "В обзоре нажми «АЗС по пути». В режиме «Кольцо» проверь оставшиеся точки и выбери, учитывать ли обратную дорогу.",
        "Нажми «Найти по кольцу». Сравни заезды, выбери заправку и открой навигацию.",
        "Вне смены открой FuelFinder в нижней панели. Можно искать рядом или по пути к одному адресу."),
    GuideStep("ВОЗВРАТ","Сверь историю",Snapshot.NAV,1458,1760,
        Rect(25f,1481f,354f,1611f),PointFrom.BOTTOM,
        "«К складу» строит обратный путь. По прибытии открой «На складе · Сверить» и нажми «Сканировать историю».",
        "В Historie zakázek листай от новых заказов к старым. Показывай адрес и Dýško с суммой одновременно.",
        "Для спорной доставки открой заказ на рабочем телефоне и сверь Cargo. Нужен номер из карточки клиента."),
    GuideStep("ИТОГИ","Закрой трассу и смену",Snapshot.HOME,766,1348,
        Rect(25f,930f,791f,1232f),PointFrom.TOP,
        "Проверь пропуски, отмены и чаевые. Нажми «Подтвердить и закрыть трассу». В «Смене» сверь число колец, заказов и сумму.",
        "После загрузки следующего кольца создай новую трассу. В конце рабочего дня нажми «Закрыть смену».",
        "Для начислений важны подтверждённые чаевые. Сумма из первого сканирования служит подсказкой до сверки."),
    GuideStep("ИТОГИ","Сравни данные с Rohlík",Snapshot.HOME,1260,1760,
        Rect(672f,1629f,798f,1748f),PointFrom.TOP,
        "После суточного обновления открой «Ещё» и «Сверка с Rohlík». Импортируй снимок и проверь цифры.",
        "В «Отчётах» посмотри результаты за нужный период. В «Ещё» также доступны смены, километраж и резервные копии.",
        "Чтобы повторить любой шаг, открой «Ещё» и нажми кнопку обучения внизу.")
)

@Composable
internal fun CourierGuide(onFinish:()->Unit,onSkip:()->Unit) {
    val pager=rememberPagerState(pageCount={ guideSteps.size })
    val scope=rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val page=pager.currentPage
    fun jump(index:Int) {
        menu=false
        expanded=false
        scope.launch { pager.scrollToPage(index.coerceIn(guideSteps.indices)) }
    }
    fun back() {
        when {
            menu -> menu=false
            expanded -> expanded=false
            page>0 -> jump(page-1)
            else -> onSkip()
        }
    }
    LaunchedEffect(page) { expanded=false }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=false)) {
        Surface(Modifier.fillMaxSize(),color=guideInk) {
            Column(Modifier.fillMaxSize().safeDrawingPadding(),
                horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max=600.dp).fillMaxWidth().padding(horizontal=10.dp,vertical=4.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={ menu=!menu }) {
                        Icon(if (menu) Icons.Rounded.ArrowBack else Icons.Rounded.FormatListBulleted,null,Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (menu) "К шагу ${page+1}" else "Все шаги",fontWeight=FontWeight.Bold)
                    }
                    Spacer(Modifier.weight(1f))
                    Text("${page+1} / ${guideSteps.size}",fontSize=14.sp,color=guideHint)
                    IconButton(onClick=onSkip) { Icon(Icons.Rounded.Close,"Закрыть обучение") }
                }
                LinearProgressIndicator(progress={ (page+1f)/guideSteps.size },
                    modifier=Modifier.widthIn(max=600.dp).fillMaxWidth().height(3.dp),trackColor=guideLine)
                if (menu) {
                    LazyColumn(Modifier.widthIn(max=600.dp).fillMaxSize(),contentPadding=PaddingValues(16.dp),
                        verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(guideSteps) { n,step ->
                            val current=n==page
                            Row(Modifier.fillMaxWidth().clip(guideShape).background(guidePanel)
                                .border(1.dp,if (current) guideOrange else guideLine,guideShape)
                                .clickable { jump(n) }.padding(16.dp),
                                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                                Text((n+1).toString().padStart(2,'0'),color=guideOrange,fontWeight=FontWeight.Bold)
                                Text(step.title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                                Icon(Icons.Rounded.ChevronRight,null,tint=guideHint)
                            }
                        }
                    }
                } else {
                    HorizontalPager(state=pager,modifier=Modifier.weight(1f).fillMaxWidth(),
                        verticalAlignment=Alignment.Top) { index ->
                        val step=guideSteps[index]
                        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter) {
                            Column(Modifier.widthIn(max=560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal=18.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                Text(step.section,color=guideOrange,fontWeight=FontWeight.Bold,letterSpacing=1.6.sp,
                                    fontSize=12.sp,lineHeight=16.sp)
                                Text(step.title,fontSize=25.sp,lineHeight=30.sp,fontWeight=FontWeight.Bold)
                                GuideImage(step,index==page && expanded) { expanded=!expanded }
                                Text(step.first,fontWeight=FontWeight.SemiBold,fontSize=16.sp,lineHeight=23.sp)
                                Text(step.second,fontSize=15.sp,lineHeight=22.sp)
                                Row(Modifier.fillMaxWidth().background(guidePanel,guideShape).padding(14.dp),
                                    horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                    Icon(Icons.Rounded.Lightbulb,null,tint=guideMint,modifier=Modifier.size(19.dp))
                                    Text(step.tip,color=guideHint,fontSize=14.sp,lineHeight=20.sp)
                                }
                            }
                        }
                    }
                    Row(Modifier.widthIn(max=600.dp).fillMaxWidth().padding(horizontal=18.dp,vertical=10.dp),
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick={ if (page>0) back() else onSkip() },
                            modifier=Modifier.weight(1f).heightIn(min=52.dp),shape=guideShape,
                            contentPadding=PaddingValues(horizontal=6.dp,vertical=10.dp)) {
                            Text(if (page>0) "Назад" else "Пропустить")
                        }
                        Button(onClick={ if (page==guideSteps.lastIndex) onFinish() else jump(page+1) },
                            modifier=Modifier.weight(1.35f).heightIn(min=52.dp),shape=guideShape) {
                            Text(if (page==guideSteps.lastIndex) "Готово" else "Далее",fontWeight=FontWeight.Bold)
                            Spacer(Modifier.width(6.dp))
                            Icon(if (page==guideSteps.lastIndex) Icons.Rounded.Check else Icons.Rounded.ArrowForward,null,Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideImage(step:GuideStep, expanded:Boolean, toggle:()->Unit) {
    val image=ImageBitmap.imageResource(step.image.resource)
    val contextAvailable=step.image.minY!=step.start || step.image.maxY!=step.end
    val top=if (expanded) step.image.minY else step.start
    val bottom=if (expanded) step.image.maxY else step.end
    Column(Modifier.fillMaxWidth().clip(guideShape).background(guidePanel)
        .border(1.dp,guideLine,guideShape).then(if (contextAvailable) Modifier.clickable(onClick=toggle) else Modifier)) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(816f/(bottom-top)).semantics {
            contentDescription="Скриншот KurierX. ${step.title}. ${step.first}"
        }) {
            val factor=size.width/816f
            clipRect {
                withTransform({
                    scale(factor,factor,Offset.Zero)
                    translate(0f,-top.toFloat())
                }) {
                    drawImage(image,dstSize=IntSize(816,1760))
                    val box=step.box
                    val radius=CornerRadius(22f,22f)
                    drawRoundRect(guideInk.copy(alpha=.78f),box.topLeft,box.size,radius,style=Stroke(12f))
                    drawRoundRect(guideMint,box.topLeft,box.size,radius,style=Stroke(6f))
                    val (tip,dir)=when(step.from) {
                        PointFrom.TOP -> Offset(box.center.x,box.top-13f) to Offset(0f,-1f)
                        PointFrom.BOTTOM -> Offset(box.center.x,box.bottom+13f) to Offset(0f,1f)
                    }
                    val normal=Offset(-dir.y,dir.x)
                    val head=tip+dir*27f
                    val tail=tip+dir*106f
                    fun arrow(tint:Color,width:Float) {
                        drawLine(tint,tail,tip,width,StrokeCap.Round)
                        drawLine(tint,head+normal*25f,tip,width,StrokeCap.Round)
                        drawLine(tint,head-normal*25f,tip,width,StrokeCap.Round)
                    }
                    arrow(guideInk.copy(alpha=.85f),19f)
                    arrow(guideMint,10f)
                }
            }
        }
        if (contextAvailable) Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.Center,
            verticalAlignment=Alignment.CenterVertically) {
            Icon(if (expanded) Icons.Rounded.ZoomIn else Icons.Rounded.ZoomOut,null,Modifier.size(18.dp),guideMint)
            Spacer(Modifier.width(7.dp))
            Text(if (expanded) "Вернуться к фрагменту" else "Показать больше",
                fontSize=13.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold,color=guideMint)
        }
    }
}
