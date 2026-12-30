import Foundation

struct TrainingQuestion {
    let prompt:String, example:String
    var choices:[String]
    let pattern:String?
    init(_ prompt:String,_ answer:String,_ second:String,_ third:String) {
        self.prompt = prompt; example = answer
        choices = [answer,second,third]; pattern = nil
    }
    init(_ prompt:String,_ answer:String,_ regex:String) {
        self.prompt = prompt; example = answer
        choices = []; pattern = regex
    }
    func correct(_ answer:String) -> Bool {
        guard let pattern else { return example == answer }
        if answer.range(of:"[-−] *[0-9]",options:.regularExpression) != nil { return false }
        let plain = answer.lowercased().decomposedStringWithCanonicalMapping
            .replacingOccurrences(of:#"\p{M}+"#,with:"",options:.regularExpression)
            .replacingOccurrences(of:"[^a-z0-9]+",with:" ",options:.regularExpression)
            .trimmingCharacters(in:.whitespaces)
        return !plain.isEmpty && plain.range(of:"^(?:\(pattern))$",options:.regularExpression) != nil
    }
}

// Reproduce Android's java.util.Random and Collections.shuffle for CzechExam V1.
// This PRNG only orders questions. The variant number uses system randomness.
private struct ExamOrder {
    var seed:UInt64
    init(_ variant:Int) { seed = UInt64(437831 * variant + 21803) ^ 0x5DEECE66D }
    mutating func next(_ limit:Int) -> Int {
        while true {
            seed = (seed &* 0x5DEECE66D &+ 11) & 0xFFFFFFFFFFFF
            let bits = Int(seed >> 17)
            if (limit & -limit) == limit { return (limit * bits) >> 31 }
            let value = bits % limit
            if bits - value + limit - 1 <= Int(Int32.max) { return value }
        }
    }
    mutating func shuffle<T>(_ values:[T]) -> [T] {
        var result = values
        for n in stride(from:values.count,through:2,by:-1) { result.swapAt(n - 1,next(n)) }
        return result
    }
}

enum TrainingQuestions {
    static func variant(_ id:Int) -> [TrainingQuestion] {
        guard (1...100).contains(id) else { return [] }
        var order = ExamOrder(id)
        var questions = Array(order.shuffle(easy).prefix(10))
        questions.append(contentsOf:order.shuffle(medium).prefix(7))
        questions.append(contentsOf:order.shuffle(free).prefix(3))
        for i in questions.indices {
            let options = order.shuffle(questions[i].choices)
            questions[i].choices = options
        }
        return questions
    }
    private static let easy:[TrainingQuestion] = [
        TrainingQuestion("Je deset hodin ráno. Jak pozdravíte zákazníka?", "Dobrý den.", "Dobrou noc.", "Na shledanou."),
        TrainingQuestion("Co znamená „platba v hotovosti“?", "Bankovky nebo mince", "Jen karta", "Už je zaplaceno"),
        TrainingQuestion("Na dveřích je „Vchod B“. Který vchod to je?", "Vchod s písmenem B", "Vchod A", "Vchod C"),
        TrainingQuestion("Co zákazník myslí slovem „taška“?", "Obal na nákup", "Číslo domu", "Peníze navíc"),
        TrainingQuestion("Kde najdete jméno člověka u vchodu?", "Na zvonku", "Na účtence za benzín", "Na tachometru"),
        TrainingQuestion("Co je „dýško“?", "Peníze navíc pro kurýra", "Cena dopravy", "Číslo objednávky"),
        TrainingQuestion("Který den je po pondělí?", "Úterý", "Neděle", "Pátek"),
        TrainingQuestion("Co znamená „zavolejte mi“?", "Použijte telefon.", "Zaklepejte.", "Počkejte dole."),
        TrainingQuestion("Která věta je otázka na adresu?", "Kde bydlíte?", "Kolik to stojí?", "Co pijete?"),
        TrainingQuestion("Na displeji je 18:00. Kolik je hodin?", "Šest večer", "Osm ráno", "Šest ráno"),
        TrainingQuestion("Které slovo patří k domu?", "Patro", "Motor", "Volant"),
        TrainingQuestion("Co znamená „výtah je mimo provoz“?", "Výtah nefunguje.", "Výtah je volný.", "Výtah jede dolů."),
        TrainingQuestion("Kde koupíte naftu?", "Na čerpací stanici", "Na poště", "V pekárně"),
        TrainingQuestion("Zákazník píše „Jsem dole.“ Kde je?", "Dole u vchodu", "Na střeše", "V posledním patře"),
        TrainingQuestion("Jak zdvořile požádáte o pomoc?", "Můžete mi prosím pomoct?", "Není zač.", "Děkuji za nákup."),
        TrainingQuestion("Které slovo znamená opak slova „vlevo“?", "Vpravo", "Rovně", "Blízko"),
        TrainingQuestion("Dnes je středa. Který den byl včera?", "Úterý", "Pátek", "Čtvrtek"),
        TrainingQuestion("V adrese „Dlouhá 16, Brno“ je název města…", "Brno", "Dlouhá", "16"),
        TrainingQuestion("Kolik minut má půl hodiny?", "30", "15", "60"),
        TrainingQuestion("Která věta říká, že zboží máte v autě?", "Nákup je v autě.", "Auto je prázdné.", "Nákup zůstal ve skladu."),
        TrainingQuestion("Co potřebujete, když prší a chcete zůstat v suchu?", "Deštník", "Sluneční brýle", "Hodiny"),
        TrainingQuestion("Jak se rozloučíte se zákazníkem?", "Na shledanou.", "Vítejte.", "Dobrý den."),
        TrainingQuestion("Kdo si objednal nákup?", "Zákazník", "Řidič jiného auta", "Prodavač benzínu"),
        TrainingQuestion("Která část adresy je PSČ?", "160 00", "Praha", "Dlouhá"),
    ]
    private static let medium:[TrainingQuestion] = [
        TrainingQuestion("Máte přijet mezi 14:15 a 14:45. Který čas je správně?", "14:30", "14:05", "14:50"),
        TrainingQuestion("Zákazník píše „Nezvoňte, dítě spí. Pošlete mi zprávu.“ Co uděláte u domu?", "Napíšu zákazníkovi.", "Dvakrát zazvoním.", "Zavolám sousedovi."),
        TrainingQuestion("Máte tři zelené a dvě bílé tašky. Jednu bílou předáte zákazníkovi. Kolik tašek vám zůstane?", "Čtyři", "Tři", "Pět"),
        TrainingQuestion("V adrese je byt 12, na zvonku je ale jiné jméno. Na co se zeptáte zákazníka?", "Jaké jméno je na zvonku?", "Kolik máte tašek?", "Kdy otevírá obchod?"),
        TrainingQuestion("Na displeji je „Zaplaceno kartou“. Kolik ještě vyberete za tento nákup?", "Nic", "Celou cenu", "Polovinu ceny"),
        TrainingQuestion("Pán má zaplatit 370 Kč. Dá vám 500 Kč a nechce dát dýško. Kolik mu vrátíte?", "130 Kč", "170 Kč", "230 Kč"),
        TrainingQuestion("Čtete „Projděte dvorem a pak zahněte doprava.“ Co uděláte jako první?", "Projdu dvorem.", "Půjdu hned doprava.", "Půjdu hned doleva."),
        TrainingQuestion("Je 8:45. Cesta trvá 20 minut. V kolik přijedete?", "9:05", "8:55", "9:15"),
        TrainingQuestion("Kolegyně říká „Přijdu v půl deváté ráno.“ V kolik přijde?", "8:30", "9:30", "9:15"),
        TrainingQuestion("Která věta říká, že zákazník bude muset čekat o deset minut déle?", "Omlouvám se, mám deset minut zpoždění.", "Jsem tu o deset minut dřív.", "Přijedu přesně včas."),
        TrainingQuestion("Na stejné adrese máte dvě objednávky pro různé lidi. Co zkontrolujete, abyste je nevyměnili?", "Jména a čísla obou objednávek", "Jen město", "Jen číslo domu"),
        TrainingQuestion("Zákazník žádá „Počkejte prosím před domem, sejdu dolů.“ Kde se potkáte?", "Venku u domu", "V bytě", "Ve skladu"),
        TrainingQuestion("Dnes je pondělí. V práci máte být pozítří. Kdy pracujete?", "Ve středu", "V úterý", "Ve čtvrtek"),
        TrainingQuestion("Na ceduli stojí „Vchod z druhé strany domu“. Kam půjdete?", "Obejdu dům.", "Půjdu do sklepa.", "Přejdu k jinému domu."),
        TrainingQuestion("Jak se zdvořile zeptáte, v jakém patře je byt?", "Můžete mi říct, ve kterém patře bydlíte?", "Kolik pater má váš dům?", "Do kolika hodin jste doma?"),
        TrainingQuestion("Kolega napsal „Vrátím se nejpozději v 16:00.“ Který návrat je příliš pozdě?", "16:10", "15:55", "16:00"),
        TrainingQuestion("Máte 12 objednávek. Pět už jste předali. Kolik jich zbývá?", "Sedm", "Osm", "Pět"),
        TrainingQuestion("V popisu je „Vchod vedle lékárny, naproti parku.“ Co je hned vedle vchodu?", "Lékárna", "Park", "Škola"),
        TrainingQuestion("Na štítku je 6 tašek. V autě jich vidíte jen 5. Co přesně řeknete kolegovi?", "Chybí mi jedna taška.", "Mám jednu tašku navíc.", "Mám všechno."),
        TrainingQuestion("Termín se změnil z 12:00 na 11:30. Jaká je změna?", "O půl hodiny dřív", "O půl hodiny později", "O hodinu dřív"),
    ]
    private static let free:[TrainingQuestion] = [
        TrainingQuestion("Byt je o patro výš než druhé patro. Ve kterém patře je? Napište číslo nebo slovo.", "Ve třetím patře", "(?:byt )?(?:je )?(?:ve? )?(?:3|tret[a-z]*)(?: patr[a-z]*)?"),
        TrainingQuestion("Dnes je pátek. V sobotu i v neděli máte volno. Který den půjdete do práce hned po víkendu?", "V pondělí", "(?:pujdu )?(?:do prace )?(?:ve? )?(?:pondel[a-z]*|po)"),
        TrainingQuestion("Přijeli jste v 9:35. Zákazník přijde za 15 minut. V kolik přijde? Napište čas číslicemi.", "9:50", "(?:prijde )?(?:v )?0?9 ?50(?: hod[a-z]*)?"),
        TrainingQuestion("Cena je 460 Kč. Zákazník platí 500 Kč a nechá vám 10 Kč navíc. Kolik korun mu vrátíte?", "30 Kč", "(?:vratim )?(?:mu )?(?:30|tricet)(?: ?(?:kc|korun[a-z]*|czk))?"),
        TrainingQuestion("Paní píše „Nejsem doma. Přijdu za chvíli. Prosím, počkejte u výtahu.“ Kde máte čekat?", "U výtahu", "(?:budu )?(?:ceka[a-z]* )?(?:u |pred |vedle )?vytah[a-z]*"),
        TrainingQuestion("Petr bydlí v ulici Krátká 9. Dnes chce nákup do práce na adresu Dlouhá 12. Napište jen ulici a číslo, kam dnes pojedete.", "Dlouhá 12", "(?:na |do )?(?:ulic[a-z]* )?dlouh[a-z]* (?:c |cislo )?12"),
        TrainingQuestion("Máte 4 tašky s ovocem a 5 s mlékem. Dvě tašky s mlékem už jsou v bytě. Kolik tašek ještě nesete?", "7 tašek", "(?:nesu |zbyva |jeste )?(?:7|sedm|sedum)(?: ?tas[a-z]*)?"),
        TrainingQuestion("Přijedete o 10 minut později než v 15:55. Napište zákazníkovi nový čas číslicemi.", "16:05", "(?:prijedu |budu tam )?(?:v )?(?:1605|16 0?5)(?: hod[a-z]*)?"),
        TrainingQuestion("Zpráva zní „Na zvonku není Novák, ale Malá.“ Napište jen příjmení, které budete hledat.", "Malá", "(?:na zvonku )?(?:je )?mal(?:a|ou|e)"),
        TrainingQuestion("Vchod A je zavřený. Vchod B je jen pro zaměstnance. Zákazník čeká u vchodu C. Napište písmeno správného vchodu.", "C", "(?:u |ke |k )?(?:vchod[a-z]* )?c"),
        TrainingQuestion("V obchodě jste od 10:15 do 10:40. Kolik minut jste tam byli?", "25 minut", "(?:byl[a-z]* (?:jsem )?(?:tam )?)?(?:25|dvacet pet|petadvacet)(?: ?min[a-z]*)?"),
        TrainingQuestion("Zákazník řekl „Volejte, prosím, až budete před domem.“ Už stojíte před domem. Co uděláte? Stačí jedno sloveso.", "Zavolám", "(?:ja |ted |hned )?(?:(?:za)?vol(?:am|at|ame|ej|ejte)|telefonu(?:ji|ju)|zatelefonu(?:ji|ju))(?: mu| ji| zakazni[a-z]*)?"),
        TrainingQuestion("Osmá zásilka byla poslední na první trase. Na druhé trase jste doručili dalších pět. Kolik zásilek jste doručili celkem?", "13 zásilek", "(?:celkem )?(?:13|trinact)(?: zasil[a-z]*)?"),
        TrainingQuestion("Na papíře je „Sraz ve středu“. Kolega píše „Sraz bude o den dřív.“ Který den bude sraz?", "V úterý", "(?:sraz )?(?:bude )?(?:ve? )?(?:uter[a-z]*|ut)"),
        TrainingQuestion("Od skladu je to k domu 8 km a od domu zpět do skladu také 8 km. Kolik kilometrů ujedete celkem?", "16 km", "(?:ujedu |celkem )?(?:16|sestnact)(?: ?(?:km|kilometr[a-z]*))?"),
        TrainingQuestion("Zákaznice píše „Nechci platit kartou. Mám bankovky.“ Jak bude platit? Napište jednu možnost slovy.", "V hotovosti", "(?:bude )?(?:platit |zaplat[iy] |plat[iy] )?(?:v )?(?:hotov(?:ost[a-z]*|e)|bankovk[a-z]*|penez[a-z]*)"),
        TrainingQuestion("U domu jsou dvě lavičky, jedna zelená a jedna modrá. Zákazník čeká u té, která má barvu trávy. Napište barvu.", "Zelená", "(?:u )?(?:te )?zelen[a-z]*(?: lavic[a-z]*)?"),
        TrainingQuestion("Přijedete pozdě. Napište jedno české slovo nebo krátkou větu, kterou se zákazníkovi omluvíte.", "Omlouvám se", "(?:dobry den )?(?:moc |velmi )?(?:omlouvam(?: se)?|promin(?:te)?|pardon|(?:je )?mi (?:to )?lito|mrzi me to)(?: za (?:to |sve |moje )?(?:zpozdeni|cekani))?"),
        TrainingQuestion("Zákazník se ptá na cestu. Má jít rovně a potom na druhou stranu než doprava. Kam má zahnout? Napište jedno slovo.", "Doleva", "(?:zah(?:nout|nete|ni) )?(?:do ?leva|vlevo|na levou stranu)"),
        TrainingQuestion("V sobotu začíná směna v šest ráno, v neděli o dvě hodiny později. V kolik hodin začíná v neděli?", "V osm hodin", "(?:zacina )?(?:v )?(?:0?8(?: ?00)?|osm|osum)(?: hod[a-z]*)?(?: rano)?"),
    ]
}
let teamTrainingGuide:[String] = [
    "01    /    ДО ВЫЕЗДА\nНажми «Добавить ученика». В первом поле укажи имя и фамилию ученика, во втором проверь свои. Для повторного дня с тем же человеком создай новую запись.",
    "02    /    СМЕНА\nВыбери фактическую дату и время начала обучения. Проверь склад. Если его нет в списке, напиши название вручную. Выбери OT или REG по типу кольца на рабочем телефоне.",
    "03    /    НА МАРШРУТЕ\nПокажи загрузку и сверку количества заказов. Попробуйте вместе найти адрес, проверить имя и пакеты, связаться с клиентом и уточнить оплату. В конце проверьте историю доставок.",
    "04    /    ПЕРЕД ТЕСТОМ\nУкажи общее число колец с учеником за этот день. Открой сохранённую запись и нажми «Изменить данные», если число изменилось. Нажми «Сгенерировать тест» и сам введи PIN.",
    "05    /    ČEŠTINA A2\nПередай телефон ученику. Для 17 вопросов выбери один ответ. В последних трёх нужен короткий ответ по-чешски. Диакритика и регистр не влияют на балл. Каждый верный ответ даёт 1 балл.",
    "06    /    ПОСЛЕ ТЕСТА\nПопроси вернуть телефон. Нажми «Předat školiteli», введи PIN и разберите ошибки вместе. Если есть внешняя анкета, внеси в неё данные записи, номер варианта и результат из 20. Отправка в Google Формы вручную.",
]
