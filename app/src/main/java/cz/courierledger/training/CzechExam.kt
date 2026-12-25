package cz.courierledger.training

import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import java.util.Random

internal enum class Level(val title: String) {
    EASY("Základ"), MEDIUM("V praxi"), OPEN("Vlastní odpověď")
}

internal data class Question(
    val level: Level,
    val prompt: String,
    val example: String,
    val choices: List<String>,
    private val evaluate: ((String) -> Boolean)? = null
) {
    fun correct(answer: String): Boolean {
        if (evaluate == null) return answer == example
        if (Regex("[-−] *[0-9]").containsMatchIn(answer)) return false
        val words = normalize(answer)
        return words.isNotBlank() && evaluate(words)
    }
}

private fun normalize(input: String) =
    Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .replace(Regex("[^a-z0-9]+"), " ").trim()

/** Short factual answers. Accept inflected Czech, extra spaces, punctuation and
 * the usual variants without diacritics. Match the entire answer, not substrings. */
private fun open(question: String, sample: String, pattern: String): Question {
    val accepted = Regex(pattern)
    return Question(Level.OPEN, question, sample, emptyList(), accepted::matches)
}

private fun choice(level: Level, question: String, correct: String, b: String, c: String) =
    Question(level, question, correct, listOf(correct,b,c))

// V1 is immutable: a saved variant must always produce the same questions and options.
internal object CzechExam {
    private val easy = buildList<Question> {
        fun q(question: String, correct: String, b: String, c: String) =
            add(choice(Level.EASY, question, correct, b, c))
        q("Je deset hodin ráno. Jak pozdravíte zákazníka?", "Dobrý den.", "Dobrou noc.", "Na shledanou.")
        q("Co znamená „platba v hotovosti“?", "Bankovky nebo mince", "Jen karta", "Už je zaplaceno")
        q("Na dveřích je „Vchod B“. Který vchod to je?", "Vchod s písmenem B", "Vchod A", "Vchod C")
        q("Co zákazník myslí slovem „taška“?", "Obal na nákup", "Číslo domu", "Peníze navíc")
        q("Kde najdete jméno člověka u vchodu?", "Na zvonku", "Na účtence za benzín", "Na tachometru")
        q("Co je „dýško“?", "Peníze navíc pro kurýra", "Cena dopravy", "Číslo objednávky")
        q("Který den je po pondělí?", "Úterý", "Neděle", "Pátek")
        q("Co znamená „zavolejte mi“?", "Použijte telefon.", "Zaklepejte.", "Počkejte dole.")
        q("Která věta je otázka na adresu?", "Kde bydlíte?", "Kolik to stojí?", "Co pijete?")
        q("Na displeji je 18:00. Kolik je hodin?", "Šest večer", "Osm ráno", "Šest ráno")
        q("Které slovo patří k domu?", "Patro", "Motor", "Volant")
        q("Co znamená „výtah je mimo provoz“?", "Výtah nefunguje.", "Výtah je volný.", "Výtah jede dolů.")
        q("Kde koupíte naftu?", "Na čerpací stanici", "Na poště", "V pekárně")
        q("Zákazník píše „Jsem dole.“ Kde je?", "Dole u vchodu", "Na střeše", "V posledním patře")
        q("Jak zdvořile požádáte o pomoc?", "Můžete mi prosím pomoct?", "Není zač.", "Děkuji za nákup.")
        q("Které slovo znamená opak slova „vlevo“?", "Vpravo", "Rovně", "Blízko")
        q("Dnes je středa. Který den byl včera?", "Úterý", "Pátek", "Čtvrtek")
        q("V adrese „Dlouhá 16, Brno“ je název města…", "Brno", "Dlouhá", "16")
        q("Kolik minut má půl hodiny?", "30", "15", "60")
        q("Která věta říká, že zboží máte v autě?", "Nákup je v autě.", "Auto je prázdné.", "Nákup zůstal ve skladu.")
        q("Co potřebujete, když prší a chcete zůstat v suchu?", "Deštník", "Sluneční brýle", "Hodiny")
        q("Jak se rozloučíte se zákazníkem?", "Na shledanou.", "Vítejte.", "Dobrý den.")
        q("Kdo si objednal nákup?", "Zákazník", "Řidič jiného auta", "Prodavač benzínu")
        q("Která část adresy je PSČ?", "160 00", "Praha", "Dlouhá")
    }
    private val medium = buildList<Question> {
        fun q(question: String, correct: String, b: String, c: String) =
            add(choice(Level.MEDIUM, question, correct, b, c))
        q("Máte přijet mezi 14:15 a 14:45. Který čas je správně?", "14:30", "14:05", "14:50")
        q("Zákazník píše „Nezvoňte, dítě spí. Pošlete mi zprávu.“ Co uděláte u domu?", "Napíšu zákazníkovi.", "Dvakrát zazvoním.", "Zavolám sousedovi.")
        q("Máte tři zelené a dvě bílé tašky. Jednu bílou předáte zákazníkovi. Kolik tašek vám zůstane?", "Čtyři", "Tři", "Pět")
        q("V adrese je byt 12, na zvonku je ale jiné jméno. Na co se zeptáte zákazníka?", "Jaké jméno je na zvonku?", "Kolik máte tašek?", "Kdy otevírá obchod?")
        q("Na displeji je „Zaplaceno kartou“. Kolik ještě vyberete za tento nákup?", "Nic", "Celou cenu", "Polovinu ceny")
        q("Pán má zaplatit 370 Kč. Dá vám 500 Kč a nechce dát dýško. Kolik mu vrátíte?", "130 Kč", "170 Kč", "230 Kč")
        q("Čtete „Projděte dvorem a pak zahněte doprava.“ Co uděláte jako první?", "Projdu dvorem.", "Půjdu hned doprava.", "Půjdu hned doleva.")
        q("Je 8:45. Cesta trvá 20 minut. V kolik přijedete?", "9:05", "8:55", "9:15")
        q("Kolegyně říká „Přijdu v půl deváté ráno.“ V kolik přijde?", "8:30", "9:30", "9:15")
        q("Která věta říká, že zákazník bude muset čekat o deset minut déle?", "Omlouvám se, mám deset minut zpoždění.", "Jsem tu o deset minut dřív.", "Přijedu přesně včas.")
        q("Na stejné adrese máte dvě objednávky pro různé lidi. Co zkontrolujete, abyste je nevyměnili?", "Jména a čísla obou objednávek", "Jen město", "Jen číslo domu")
        q("Zákazník žádá „Počkejte prosím před domem, sejdu dolů.“ Kde se potkáte?", "Venku u domu", "V bytě", "Ve skladu")
        q("Dnes je pondělí. V práci máte být pozítří. Kdy pracujete?", "Ve středu", "V úterý", "Ve čtvrtek")
        q("Na ceduli stojí „Vchod z druhé strany domu“. Kam půjdete?", "Obejdu dům.", "Půjdu do sklepa.", "Přejdu k jinému domu.")
        q("Jak se zdvořile zeptáte, v jakém patře je byt?", "Můžete mi říct, ve kterém patře bydlíte?", "Kolik pater má váš dům?", "Do kolika hodin jste doma?")
        q("Kolega napsal „Vrátím se nejpozději v 16:00.“ Který návrat je příliš pozdě?", "16:10", "15:55", "16:00")
        q("Máte 12 objednávek. Pět už jste předali. Kolik jich zbývá?", "Sedm", "Osm", "Pět")
        q("V popisu je „Vchod vedle lékárny, naproti parku.“ Co je hned vedle vchodu?", "Lékárna", "Park", "Škola")
        q("Na štítku je 6 tašek. V autě jich vidíte jen 5. Co přesně řeknete kolegovi?", "Chybí mi jedna taška.", "Mám jednu tašku navíc.", "Mám všechno.")
        q("Termín se změnil z 12:00 na 11:30. Jaká je změna?", "O půl hodiny dřív", "O půl hodiny později", "O hodinu dřív")
    }
    private val free = listOf(
        open("Byt je o patro výš než druhé patro. Ve kterém patře je? Napište číslo nebo slovo.",
            "Ve třetím patře", "(?:byt )?(?:je )?(?:ve? )?(?:3|tret[a-z]*)(?: patr[a-z]*)?"),
        open("Dnes je pátek. V sobotu i v neděli máte volno. Který den půjdete do práce hned po víkendu?",
            "V pondělí", "(?:pujdu )?(?:do prace )?(?:ve? )?(?:pondel[a-z]*|po)"),
        open("Přijeli jste v 9:35. Zákazník přijde za 15 minut. V kolik přijde? Napište čas číslicemi.",
            "9:50", "(?:prijde )?(?:v )?0?9 ?50(?: hod[a-z]*)?"),
        open("Cena je 460 Kč. Zákazník platí 500 Kč a nechá vám 10 Kč navíc. Kolik korun mu vrátíte?",
            "30 Kč", "(?:vratim )?(?:mu )?(?:30|tricet)(?: ?(?:kc|korun[a-z]*|czk))?"),
        open("Paní píše „Nejsem doma. Přijdu za chvíli. Prosím, počkejte u výtahu.“ Kde máte čekat?",
            "U výtahu", "(?:budu )?(?:ceka[a-z]* )?(?:u |pred |vedle )?vytah[a-z]*"),
        open("Petr bydlí v ulici Krátká 9. Dnes chce nákup do práce na adresu Dlouhá 12. Napište jen ulici a číslo, kam dnes pojedete.",
            "Dlouhá 12", "(?:na |do )?(?:ulic[a-z]* )?dlouh[a-z]* (?:c |cislo )?12"),
        open("Máte 4 tašky s ovocem a 5 s mlékem. Dvě tašky s mlékem už jsou v bytě. Kolik tašek ještě nesete?",
            "7 tašek", "(?:nesu |zbyva |jeste )?(?:7|sedm|sedum)(?: ?tas[a-z]*)?"),
        open("Přijedete o 10 minut později než v 15:55. Napište zákazníkovi nový čas číslicemi.",
            "16:05", "(?:prijedu |budu tam )?(?:v )?(?:1605|16 0?5)(?: hod[a-z]*)?"),
        open("Zpráva zní „Na zvonku není Novák, ale Malá.“ Napište jen příjmení, které budete hledat.",
            "Malá", "(?:na zvonku )?(?:je )?mal(?:a|ou|e)"),
        open("Vchod A je zavřený. Vchod B je jen pro zaměstnance. Zákazník čeká u vchodu C. Napište písmeno správného vchodu.",
            "C", "(?:u |ke |k )?(?:vchod[a-z]* )?c"),
        open("V obchodě jste od 10:15 do 10:40. Kolik minut jste tam byli?",
            "25 minut", "(?:byl[a-z]* (?:jsem )?(?:tam )?)?(?:25|dvacet pet|petadvacet)(?: ?min[a-z]*)?"),
        open("Zákazník řekl „Volejte, prosím, až budete před domem.“ Už stojíte před domem. Co uděláte? Stačí jedno sloveso.",
            "Zavolám", "(?:ja |ted |hned )?(?:(?:za)?vol(?:am|at|ame|ej|ejte)|telefonu(?:ji|ju)|zatelefonu(?:ji|ju))(?: mu| ji| zakazni[a-z]*)?"),
        open("Osmá zásilka byla poslední na první trase. Na druhé trase jste doručili dalších pět. Kolik zásilek jste doručili celkem?",
            "13 zásilek", "(?:celkem )?(?:13|trinact)(?: zasil[a-z]*)?"),
        open("Na papíře je „Sraz ve středu“. Kolega píše „Sraz bude o den dřív.“ Který den bude sraz?",
            "V úterý", "(?:sraz )?(?:bude )?(?:ve? )?(?:uter[a-z]*|ut)"),
        open("Od skladu je to k domu 8 km a od domu zpět do skladu také 8 km. Kolik kilometrů ujedete celkem?",
            "16 km", "(?:ujedu |celkem )?(?:16|sestnact)(?: ?(?:km|kilometr[a-z]*))?"),
        open("Zákaznice píše „Nechci platit kartou. Mám bankovky.“ Jak bude platit? Napište jednu možnost slovy.",
            "V hotovosti", "(?:bude )?(?:platit |zaplat[iy] |plat[iy] )?(?:v )?(?:hotov(?:ost[a-z]*|e)|bankovk[a-z]*|penez[a-z]*)"),
        open("U domu jsou dvě lavičky, jedna zelená a jedna modrá. Zákazník čeká u té, která má barvu trávy. Napište barvu.",
            "Zelená", "(?:u )?(?:te )?zelen[a-z]*(?: lavic[a-z]*)?"),
        open("Přijedete pozdě. Napište jedno české slovo nebo krátkou větu, kterou se zákazníkovi omluvíte.",
            "Omlouvám se", "(?:dobry den )?(?:moc |velmi )?(?:omlouvam(?: se)?|promin(?:te)?|pardon|(?:je )?mi (?:to )?lito|mrzi me to)(?: za (?:to |sve |moje )?(?:zpozdeni|cekani))?"),
        open("Zákazník se ptá na cestu. Má jít rovně a potom na druhou stranu než doprava. Kam má zahnout? Napište jedno slovo.",
            "Doleva", "(?:zah(?:nout|nete|ni) )?(?:do ?leva|vlevo|na levou stranu)"),
        open("V sobotu začíná směna v šest ráno, v neděli o dvě hodiny později. V kolik hodin začíná v neděli?",
            "V osm hodin", "(?:zacina )?(?:v )?(?:0?8(?: ?00)?|osm|osum)(?: hod[a-z]*)?(?: rano)?")
    )
    fun variant(id: Int): List<Question> {
        require(id in 1..100)
        val random = Random(437831L * id + 21803)
        fun <T> mix(list: List<T>): List<T> = list.toMutableList().also { Collections.shuffle(it, random) }
        return (mix(easy).take(10) + mix(medium).take(7) + mix(free).take(3))
            .map { it.copy(choices = mix(it.choices)) }
    }

    /** Empty input and unfinished attempts never count as a submission. */
    fun score(questions: List<Question>, answers: List<String>): Int {
        require(questions.size == 20 && answers.size == 20 && answers.all { it.isNotBlank() })
        return questions.indices.count { questions[it].correct(answers[it]) }
    }
}
