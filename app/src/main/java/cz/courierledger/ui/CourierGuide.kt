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
    COUNT(R.drawable.guide_route_count),
    RINGS(R.drawable.guide_rings,48,1258),
    RING(R.drawable.guide_ring_detail),
    MORE_ROUTES(R.drawable.guide_more_routes),
    ROUTE(R.drawable.guide_route),
    ADDRESS(R.drawable.guide_address,280),
    NAV(R.drawable.guide_active,1458),
    CORRECTION(R.drawable.guide_correction),
    MONTHS(R.drawable.reports_months),
    START(R.drawable.guide_portal_start),
    RUNNING(R.drawable.guide_portal_running),
    REVIEW(R.drawable.guide_portal_review),
    VALUES(R.drawable.guide_portal_values,220),
    PLAN(R.drawable.guide_portal_plan),
    OPENING(R.drawable.guide_portal_opening,48,730),
    RESULT(R.drawable.guide_portal_result,48,804)
}
private enum class PointFrom { TOP, BOTTOM }
private data class GuideStep(
    val section:String, val title:String,
    val image:Snapshot, val start:Int, val end:Int,
    val box:Rect, val from:PointFrom,
    val first:String, val second:String, val tip:String
)

private val guideSteps = listOf(
    GuideStep("БЛОКИ","Запроси график",Snapshot.HOME,54,554,
        Rect(690f,88f,782f,175f),PointFrom.BOTTOM,
        "Открой календарь и нажми «Запросить блоки / изменить график». Выбери даты, время или пожелание выходного.",
        "Важный выходной и запрос на заполненное время требуют причины. Заявка ждёт решения координатора и сама место не занимает.",
        "Пожелания на следующий месяц — до конца 20-го по чешскому времени. Позже можно запросить изменение."),
    GuideStep("СВЯЗЬ","Узнавай об изменениях",Snapshot.HOME,54,554,
        Rect(690f,88f,782f,175f),PointFrom.BOTTOM,
        "Добавь телефон +420 и email в аккаунте: так координатор сможет связаться с тобой. Старое напоминание можно закрыть.",
        "После публикации координатором календарь обновится автоматически. Перенос на другой склад сначала появится как предложение: подтверди или отклони его.",
        "На бесплатном тарифе обновления и уведомления доступны, пока приложение открыто."),
    GuideStep("СМЕНА","Загрузи график",Snapshot.HOME,54,554,
        Rect(690f,88f,782f,175f),PointFrom.BOTTOM,
        "На экране «Смена» нажми календарь справа вверху. Выбери «Импорт скриншота» или «Камера».",
        "Проверь месяц, дни, время начала, склад и число колец. Нажми «Сохранить график за месяц».",
        "Новый импорт заменяет план выбранного месяца. Сверь все блоки до сохранения."),
    GuideStep("СМЕНА","Встань в очередь",Snapshot.HOME,1260,1760,
        Rect(16f,1629f,149f,1748f),PointFrom.TOP,
        "Когда встанешь в очередь Rohlík, открой «Смена». Нажми «Встать во фронту». С этого момента считается ожидание.",
        "Когда получишь рампу, нажми «Упала рампа»: очередь остановится и начнётся погрузка. Если ещё нет графика, выбери «Задать план вручную».",
        "На один рабочий день достаточно одной смены. Новую трассу открывай для каждого выезда."),
    GuideStep("УЧЁТ","Выбери стиль учёта",Snapshot.HOME,54,554,
        Rect(690f,88f,782f,175f),PointFrom.BOTTOM,
        "В «Ещё → Настройки → Стиль учёта» выбери полный или упрощённый режим. Изменение действует со следующей смены.",
        "В полном режиме отмечай очередь, рампу, выезд и возврат. В упрощённом достаточно в конце дня считать Historie zakázek и проверить спорные строки.",
        "Проверь склад, тип и количество заказов на каждой трассе перед сохранением дня. Пока типы не подтверждены, заработок предварительный."),
    GuideStep("ЗАГРУЗКА","Считай заказы и километры",Snapshot.COUNT,165,758,
        Rect(29f,394f,787f,493f),PointFrom.BOTTOM,
        "После отметки «Упала рампа» нажми «Сканировать заказы» → «Считать заказы и километры».",
        "Покажи две ячейки рабочего телефона вместе с числами. Zbýv. zakázek показывает число заказов, Zbývající trasa — оставшиеся километры.",
        "Сканируй до первой доставки. После выезда Rohlík уже показывает меньший остаток."),
    GuideStep("ЗАГРУЗКА","Проверь километраж",Snapshot.COUNT,375,943,
        Rect(26f,627f,790f,741f),PointFrom.TOP,
        "Сверь оба числа. В примере на трассе 18 заказов и 44,5 км. Если камера ошиблась, нажми «Изменить». Если расстояния нет, нажми «Добавить км».",
        "Проверь тип трассы и склад. Нажми «К списку клиентов». Можно продолжить и без километража.",
        "Повторный скан сохраняет ручную правку. Чтобы считать километры заново, нажми «Изменить» → «Очистить»."),
    GuideStep("СКАНЕР","Пролистай клиентов",Snapshot.HOME,422,954,
        Rect(51f,690f,765f,808f),PointFrom.TOP,
        "Нажми «Сканировать список». Помести в кадр имя, адрес с номером дома и всю строку Tašky. Дождись зелёной рамки.",
        "Внизу видны четыре последних принятых заказа. Самый новый выделен снизу. Коснись заголовка, чтобы свернуть список или развернуть его.",
        "Листай с перекрытием в одну карточку. Одинаковые адрес, ташки и чаевые в одной трассе считаются одним заказом, даже если OCR по-разному прочитал имя. Янтарная рамка означает, что проверка ещё идёт. Для фокусировки коснись текста."),
    GuideStep("СКАНЕР","Исправь пропуски",Snapshot.HOME,542,1074,
        Rect(52f,816f,451f,909f),PointFrom.BOTTOM,
        "Нажми «Изменить клиентов» в «Смене». Сверь имя, пакеты, этаж, чаевые и адрес. Нажми на строку для исправления.",
        "В Tašky смотри на последнюю скобку. Например, A(3) · C(3) · F(0) · (6) означает 6 пакетов.",
        "«Похож на №…» означает, что повтор пока не добавлен. Покажи обе карточки вместе, если это разные заказы."),
    GuideStep("АДРЕСА","Исправь адрес заказа",Snapshot.CORRECTION,323,808,
        Rect(116f,477f,700f,794f),PointFrom.TOP,
        "Открой «Смена» → «Изменить клиентов» и выбери заказ. В пути нажми карандаш в карточке адреса. При сверке открой строку доставки.",
        "Исправь адрес под фамилией, оставь галочку переноса и нажми «Сохранить». При следующем скане верного адреса увидишь свои метки, заметки и точки.",
        "Если заказ перенесли в другой дом, сними галочку. Для переноса своих опубликованных меток нужен интернет."),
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
        "Если курьеры указали парковку, кнопку «К парковке» найдёшь в карточке адреса. После доставки нажми «Далее». Если включён GPS, карточка может смениться после подтверждённого отъезда и приближения к следующему дому.",
        "Автопереход меняет только карточку, навигатор и доставку не запускает. При ручном выборе точки автоматика до конца трассы отключается."),
    GuideStep("FUELFINDER","Найди АЗС по пути",Snapshot.ROUTE,908,1450,
        Rect(27f,1131f,788f,1257f),PointFrom.BOTTOM,
        "В обзоре нажми «АЗС по пути». В режиме «Кольцо» проверь оставшиеся точки и выбери, учитывать ли обратную дорогу.",
        "Нажми «Найти по кольцу». Сравни заезды, выбери заправку и открой навигацию.",
        "Вне смены открой FuelFinder в нижней панели. Можно искать рядом или по пути к одному адресу."),
    GuideStep("ВОЗВРАТ","Сверь историю",Snapshot.NAV,1458,1760,
        Rect(25f,1481f,354f,1611f),PointFrom.BOTTOM,
        "«К складу» строит обратный путь. По прибытии нажми «Я уже на складе». Время возврата сохранится сразу, сверить историю можно позже. «Сверить сейчас» сначала отмечает возврат, затем открывает сверку.",
        "В Historie zakázek листай от новых к старым. Показывай адрес и Dýško с суммой вместе. Внизу видны последние четыре сверенных заказа с номерами из трассы.",
        "Для спорной доставки открой заказ на рабочем телефоне и сверь Cargo. Нужен номер из карточки клиента."),
    GuideStep("ИТОГИ","Проверь итог смены",Snapshot.RINGS,435,955,
        Rect(25f,600f,791f,941f),PointFrom.TOP,
        "Сверь пропуски, отмены и чаевые. Нажми «Подтвердить и закрыть трассу». В «Смене» рядом с прогрессом появится сумма километров закрытых трасс.",
        "OT на 22 км и Region на 44,5 км дают три кольца и 66,5 км. Расстояние Region прибавляется один раз.",
        "В итог идёт дистанция с рабочего телефона до выезда. Если известны не все расстояния, под шкалой появится подсказка."),
    GuideStep("ИТОГИ","Открой нужную трассу",Snapshot.RING,55,648,
        Rect(23f,207f,515f,324f),PointFrom.TOP,
        "В «Смене» нажми «Кольца за смену». Сразу откроется последняя закрытая трасса. Если их несколько, выбери номер сверху.",
        "Сверь заказы, клиентов и кольца. Цветная полоса показывает, сколько в доходе базовой оплаты, доплаты за Region и чаевых.",
        "Прокрути ниже, чтобы проверить километраж и список клиентов. Для правки нажми «Изменить» под адресом."),
    GuideStep("ИТОГИ","Уточни километраж",Snapshot.RING,654,1157,
        Rect(24f,971f,792f,1140f),PointFrom.TOP,
        "В карточке закрытой трассы найди «Километраж трассы». Если камера пропустила расстояние, нажми «Добавить км», введи число и сохрани.",
        "Чтобы заменить сохранённое число, нажми «Изменить км». Подтверди доступ к расширенному режиму. Итог смены пересчитается.",
        "Вводи километры только этой трассы. Следующий выезд начинай с нового скана. В конце дня нажми «Закрыть смену»."),
    GuideStep("ИСТОРИЯ","Найди прошлую трассу",Snapshot.MORE_ROUTES,63,620,
        Rect(24f,390f,791f,549f),PointFrom.TOP,
        "Нажми «Ещё» → «Закрытые трассы». История сгруппирована по дням. Последние выезды находятся сверху.",
        "Найди нужную дату, склад и тип трассы. Нажми на карточку, чтобы посмотреть начисления, километраж и клиентов.",
        "Кнопка «Назад» вернёт тебя на прежнее место в списке. Трассы прошлых смен не увеличивают сегодняшний километраж."),
    GuideStep("ОТЧЁТЫ","Сравни месяцы на графике",Snapshot.MONTHS,54,625,
        Rect(33f,312f,401f,424f),PointFrom.TOP,
        "Открой «Отчёты» → «Месяц». Включи сравнение и нажми на название второго месяца. Выбери «Все месяцы».",
        "Нажми «Доход по трассам», чтобы выбрать заказы, чаевые или время. Коснись линии, чтобы увидеть итог на конкретное число.",
        "Для честного сравнения выбери одинаковое число дней. Внизу можно скрывать отдельные месяцы."),
    GuideStep("ЭТАПЫ","Возврат и новая очередь",Snapshot.RINGS,435,955,
        Rect(25f,600f,791f,941f),PointFrom.TOP,
        "После «Я уже на складе» начинается «Мимо фронты». Сверка и закрытие трассы не обнуляют этот интервал.",
        "Когда снова встанешь в очередь, нажми «Встать во фронту». После последней трассы закрой смену. Время этапов можно исправить вручную.",
        "После выполнения плана появляется «Ещё одна трасса?». Числовой прогноз доступен только при достаточном количестве похожих выездов."),
    GuideStep("ПРОГРЕСС","Горилла, звания и гардероб",Snapshot.MONTHS,54,554,
        Rect(25f,100f,791f,450f),PointFrom.BOTTOM,
        "Открой «Ещё → Мой прогресс». Горилла растёт по подтверждённым доставкам текущего месяца: 22 формы от 50 до 1 100 заказов.",
        "Звания считаются за всё время и сохраняются в новом месяце. Выполняй условия наград, открывай одежду и меняй наряд в гардеробе.",
        "Мемы со звуком включены по умолчанию. Отключить юмор и крик толпы в ролике рекорда можно в настройках. Все реакции сохраняются в профиле."),
    GuideStep("АРХИВ","Мои месяцы и разбор дня",Snapshot.MONTHS,54,554,
        Rect(25f,100f,791f,450f),PointFrom.BOTTOM,
        "Открой «Ещё → Мои месяцы». Выбирай месяц: заказы, смены, кольца, пробег, пакеты, чаевые и награды собраны в одной карточке.",
        "Под рекордом чаевых перечислены все клиенты с одинаковой максимальной суммой. Нажатие на адрес открывает карту.",
        "Выбери день, чтобы увидеть «Куда ушло время». Неизвестные этапы отмечены прочерками. В отчётах доступна карта районов."),
    GuideStep("ПОРТАЛ","Выбери окно портала",Snapshot.START,199,843,
        Rect(62f,618f,754f,738f),PointFrom.TOP,
        "Сначала войди в Kurýrní portál. В KurierX открой «Ещё» → «Kurýrní portál» → «Выбрать окно портала». Проверь, что в обоих приложениях выбран твой профиль.",
        "Выбери «Одно приложение» и окно Kurýrní portál. Если Android предлагает только весь экран, отмени выбор. Пока идёт сканирование, не вводи пароли и коды.",
        "Нужен Android 14 или новее с показом одного окна. Для быстрого запуска добавь плитку «Сверка KurierX» в шторку телефона."),
    GuideStep("ПОРТАЛ","Покажи нужные разделы",Snapshot.RUNNING,195,775,
        Rect(62f,634f,754f,735f),PointFrom.TOP,
        "В портале задержись на обзоре с заказами, чаевыми, кармой и рейтингом. Для бонусов и штрафов открой их разделы и покажи итог вместе с валютой.",
        "Нужен график? Открой «Moje bloky» и покажи целый месяц на пару секунд. Затем вернись в KurierX и нажми «Остановить и проверить».",
        "Сеанс длится до трёх минут. Можно считать только график или только показатели. Кадры на телефоне не сохраняются."),
    GuideStep("ГРАФИК","Проверь блоки из Moje bloky",Snapshot.PLAN,547,1118,
        Rect(50f,850f,764f,979f),PointFrom.TOP,
        "Счётчик «18 из 23» показывает прогресс. Для переноса дат на экране должны быть видны название месяца, год, дни недели и вся сетка календаря.",
        "Сверь число блоков и колец, затем проверь каждый день. В примере 13 ноября нужно приехать в Liboc к 06:30 на три кольца.",
        "Сними галочку у ошибочной строки. Если два варианта начинаются одновременно, выбери верный. Пропущенные дни можно досканировать."),
    GuideStep("ГРАФИК","Добавь смены в календарь",Snapshot.PLAN,987,1550,
        Rect(57f,1335f,759f,1436f),PointFrom.TOP,
        "Нажми «Добавить в календарь». В «Смене» открой календарь справа вверху и проверь нужный месяц. Точные повторы приложение пропустит.",
        "Если склад или число колец на это время отличаются, проверь день в календаре и повтори импорт. Ранее закрытые смены сохранятся.",
        "Портал добавляет выбранные блоки. Отдельная кнопка «Сохранить график за месяц» при импорте скриншота заменяет план месяца."),
    GuideStep("СВЕРКА","Укажи последний учтённый день",Snapshot.REVIEW,636,1145,
        Rect(54f,934f,562f,1135f),PointFrom.TOP,
        "Закрой трассы и смену, дождись обновления Rohlík. Выбери день, по который портал уже учёл заказы. Если 13 ноября видны итоги за 12-е, нажми «Днём ранее».",
        "Для другой даты нажми «Изменить». «Aktualizace dat» показывает время обновления. Последний учтённый день проверь отдельно.",
        "Данные за сегодня предварительные. Когда портал закроет день, повтори скан и укажи ту же дату."),
    GuideStep("СВЕРКА","Проверь суммы и отметки",Snapshot.REVIEW,1034,1605,
        Rect(52f,1144f,764f,1258f),PointFrom.BOTTOM,
        "Оставь галочки только у верных цифр. Если в портале видна отдельная операция, сними отметку с неё. Повторный показ одной суммы не удвоит итог.",
        "Подтверди период сумм, только если все выбранные суммы накоплены с 1-го числа по указанную дату. Иначе они останутся в истории без сверки.",
        "Бонусы учитываются вместе с компенсациями. Начисления сравниваются до вычета топлива и авансов."),
    GuideStep("СВЕРКА","Сохрани точку отсчёта",Snapshot.VALUES,905,1457,
        Rect(25f,1312f,790f,1416f),PointFrom.TOP,
        "Начал вести учёт посреди месяца? Нажми «Сохранить точку отсчёта». Даже если в портале уже 600 заказов, KurierX не посчитает их расхождением.",
        "Первый итог задаёт границу. Вводить старые заказы вручную не нужно. График и показания сохраняются отдельными кнопками.",
        "Включи «Напомнить на следующий день», если нужен один сигнал примерно в это же время. Сканирование ты запускаешь сам."),
    GuideStep("СВЕРКА","Повтори скан после смены",Snapshot.OPENING,120,717,
        Rect(22f,596f,794f,700f),PointFrom.TOP,
        "На 12 ноября в портале 180 заказов. После работы 13-го закрой трассы и смену. KurierX сам возьмёт из них число доставок.",
        "После обновления Rohlík открой «Отчёты» → «Обновить из портала». Покажи тот же счётчик, выбери 13-е и нажми «Сохранить и сверить».",
        "Скан за 12-е уточнит первую цифру. Для сравнения нужна следующая дата. В начале месяца задай новую точку для месячного счётчика."),
    GuideStep("СВЕРКА","Разберись с разницей",Snapshot.RESULT,48,580,
        Rect(18f,257f,798f,431f),PointFrom.BOTTOM,
        "В портале стало 212 заказов, было 180. За 13 ноября прибавилось 32. В закрытой смене KurierX их 29. Разница +3 означает, что Rohlík учёл на три заказа больше.",
        "Если видишь минус, больше заказов в KurierX. Проверь даты под показателем, закрытие смен и отмены. Если смен нет, открой «Отчёты» и проверь заказы за эти дни.",
        "Сверка не меняет заказы и начисления. Вернуться к инструкции можно кнопкой «Обучение» в портале.")
)

@Composable
internal fun CourierGuide(onFinish:()->Unit,onSkip:()->Unit,openPortal:Boolean=false) {
    val firstPage = if (openPortal) guideSteps.indexOfFirst { it.section == "ПОРТАЛ" }.coerceAtLeast(0) else 0
    val pager=rememberPagerState(initialPage=firstPage, pageCount={ guideSteps.size })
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
            openPortal && page==firstPage -> onSkip()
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
                            Text(if (openPortal && page==firstPage) "К порталу" else if (page>0) "Назад" else "Пропустить")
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
