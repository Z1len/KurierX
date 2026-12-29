package cz.courierledger.capacity

import cz.courierledger.db.Warehouse
import java.time.*

internal fun czechPhone(value: String): String? {
    val digits=value.replace(Regex("[\\s()\\-]"),"").removePrefix("+420")
    return ("+420"+digits).takeIf { digits.matches(Regex("[0-9]{9}")) }
}
internal fun contactEmail(value: String): String? = value.trim().takeIf {
    it.length<=254 && it.matches(Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
}
/** Accept a local number or a pasted Czech international number, never store grouping spaces. */
internal fun phoneInputDigits(value: String): String {
    val trimmed = value.trim()
    val digits = trimmed.filter { it in '0'..'9' }
    val local = when {
        trimmed.startsWith("+420") -> digits.removePrefix("420")
        digits.startsWith("00420") -> digits.removePrefix("00420")
        digits.length > 9 && digits.startsWith("420") -> digits.removePrefix("420")
        else -> digits
    }
    return local.take(9)
}
internal fun phoneView(value:String)=value.filter(Char::isDigit).take(9).chunked(3).joinToString(" ")
internal fun initialPlanning(month:YearMonth,now:Instant=Instant.now()):Boolean {
    val date=now.atZone(ZoneId.of("Europe/Prague")).toLocalDate()
    return month==YearMonth.from(date).plusMonths(1) && date.dayOfMonth<=20
}
internal data class CapacityBlock(val date:String,val start:Int,val rings:Int,val warehouse:Warehouse) {
    fun fields():Map<String,Any> = mapOf("date" to date,"start" to start,"rings" to rings,"warehouse" to warehouse.name)
    companion object {
        fun read(value:Any?,month:String):CapacityBlock {
            val m=value as? Map<*,*> ?: error("Некорректный блок")
            val date=m["date"] as? String ?: error("Нет даты")
            check(LocalDate.parse(date).toString()==date && date.startsWith("$month-")) {"Проверь месяц графика"}
            fun integer(key:String):Int {
                val n=m[key] as? Number ?: error("Некорректное $key")
                return n.toInt().also {check(it.toDouble()==n.toDouble())}
            }
            val start=integer("start"); val rings=integer("rings")
            check(start in 0..1439 && (rings==4 || rings==3&&start==390)) {"Некорректное время или кольца"}
            return CapacityBlock(date,start,rings,Warehouse.valueOf(m["warehouse"] as? String ?: ""))
        }
        fun list(value:Any?,month:String):List<CapacityBlock> {
            val rows=(value as? List<*>)?.map{read(it,month)} ?: error("График повреждён")
            check(rows.size<=31 && rows.distinctBy{it.date}.size==rows.size) {"Повтор дня в графике"}
            return rows.sortedBy{it.date}
        }
    }
}

internal fun encodeCapacityDays(days:List<Map<String,Any>>):List<String> = days.map { d->
    val work=d["kind"]=="WORK"
    listOf(d["date"],d["kind"],if(work)d["start"] else 0,if(work)d["rings"] else 0,(d["reason"] as? String).orEmpty().replace('\u001f',' ').trim()).joinToString("|")
}
internal fun decodeCapacityDays(value:Any?):List<Map<String,Any>> = (value as? List<*>).orEmpty().mapNotNull{ v->
    if(v is String){val p=v.split('|');if(p.size<5)null else mapOf("date" to p[0],"kind" to p[1],"start" to (p[2].toIntOrNull()?:0),"rings" to (p[3].toIntOrNull()?:0),"reason" to p.drop(4).joinToString("|"))}
    else null
}
