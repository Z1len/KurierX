package cz.courierledger.training

import java.net.URI
import java.security.SecureRandom
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal val trainingDate: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
internal val trainingTime: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

internal data class SessionForm(
    val trainerName: String,
    val studentName: String = "",
    val date: String = LocalDate.now().toString(),
    val warehouse: String,
    val cycle: String = "",
    val start: String = LocalTime.now().format(trainingTime),
    val rounds: String = ""
) {
    private fun clean(name: String) = name.trim().replace(Regex("\\s+"), " ")
    fun trimmed() = copy(trainerName = clean(trainerName), studentName = clean(studentName),
        warehouse = clean(warehouse), rounds = rounds.toIntOrNull()?.toString().orEmpty())

    fun error(): String? {
        fun fullName(text: String): Boolean {
            val name = clean(text)
            return name.length in 3..100 && name.split(' ').size >= 2 &&
                name.split(' ').all { it.any(Char::isLetter) } && name.all { it.isLetter() || it in " .-’'" }
        }
        return when {
            !fullName(studentName) -> "Введи имя и фамилию ученика."
            !fullName(trainerName) -> "Введи имя и фамилию наставника."
            runCatching { LocalDate.parse(date) }.isFailure -> "Выбери дату обучения."
            warehouse.trim().length !in 2..60 -> "Укажи название склада."
            cycle !in listOf("OT","REG") -> "Выбери тип кольца."
            !start.matches(Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) -> "Проверь время начала."
            rounds.toIntOrNull()?.let { it in 0..99 } != true -> "Укажи число пройденных колец. До первого выезда поставь 0."
            else -> null
        }
    }
}

internal data class LearningLinks(val formUrl: String = "", val guideUrl: String = "", val notes: String = "") {
    private fun valid(link: String): Boolean = link.isBlank() || runCatching {
        val uri = URI(link)
        link.length <= 2048 && uri.scheme.equals("https", true) && uri.userInfo == null &&
            !uri.host.isNullOrBlank() && uri.host.contains('.')
    }.getOrDefault(false)
    fun valid() = valid(formUrl) && valid(guideUrl) && notes.length <= 2000
    fun cleaned() = LearningLinks(formUrl.trim(), guideUrl.trim(), notes.trim())
}

internal data class Session(
    val id: String,
    val form: SessionForm,
    val createdAt: Long = System.currentTimeMillis(),
    val variant: Int? = null,
    val answers: List<String> = List(20) { "" },
    val score: Int? = null,
    val finishedAt: Long? = null,
    val pending: Boolean = true
) {
    val progress: Int get() = answers.count { it.isNotBlank() }
    val stage: Int get() = when { score != null -> 2; variant != null -> 1; else -> 0 }

    fun begin(): Session {
        require(form.error() == null && score == null)
        if (variant != null) return this
        return copy(variant = SecureRandom().nextInt(100) + 1, pending = true)
    }

    fun answer(index: Int, text: String): Session {
        require(variant != null && score == null && index in 0..19)
        return copy(answers = answers.toMutableList().apply { set(index,text.take(180)) })
    }

    fun submit(): Session {
        require(score == null)
        val questions = CzechExam.variant(requireNotNull(variant))
        return copy(score = CzechExam.score(questions, answers), finishedAt = System.currentTimeMillis(), pending = true)
    }
}
