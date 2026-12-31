private func check(_ condition: @autoclosure () -> Bool, _ message: String) {
    if !condition() { fatalError("Capture regression: \(message)") }
}

private func photo(_ lines: [String]) -> KXScanBatch {
    KXScanBatch(boxes: lines.enumerated().map { index, text in
        KXBox(text: text, rect: CGRect(x: 0.08, y: 0.04 + Double(index) * 0.045, width: 0.76, height: 0.025))
    })
}

private func observed(_ cards: [KXScanCard]) -> KXScanBatch {
    var batch = KXScanBatch(boxes: [])
    batch.cards = cards
    return batch
}

private func dashboard(_ orders: Int?, _ kilometers: Double?, quality: Float = 1) -> KXScanBatch {
    var batch = KXScanBatch(boxes: [])
    batch.orders = orders; batch.kilometers = kilometers; batch.quality = quality
    return batch
}

// Fictional geometry equivalents of the courier screen. No real photos,
// recipients or addresses are included in these public regression fixtures.
private func courierCard(top: Double, name: String, address: String, clock: String,
                         price: String = "1 257,00 Kč", tip: String = "25,00 Kč",
                         bags: String = "A(3) - C(4) - F(1) - (8)", point: Bool = false,
                         history: Bool = true) -> [KXBox] {
    func box(_ text: String, _ x: Double, _ y: Double, _ width: Double, _ height: Double = 0.018) -> KXBox {
        KXBox(text: text, rect: CGRect(x: x, y: top+y, width: width, height: height))
    }
    var boxes = [
        box(history ? "Doručeno v" : "Plánovaný příjezd", 0.20,0,0.22),
        box("Objednáno na",0.66,0,0.23),
        box("30. 12. 2026 \(clock)",0.13,0.028,0.39),
        box("18:00 - 19:00",0.66,0.028,0.25),
        box(name,0.08,0.065,0.71,0.025),
        box(address,0.08,0.100,0.72),
        box("Cena:",0.08,0.135,0.16),
        box(price,0.49,0.161,0.28),
        box("Dýško:",0.08,0.160,0.16),
        box(tip,0.49,0.186,0.28),
        box("Tašky:",0.08,0.210,0.16),
        box(bags,0.39,0.214,0.39),
        box("Typ platby:",0.08,0.242,0.22),
        box("Placeno kartou",0.49,0.245,0.29)
    ]
    if point { boxes.append(KXBox(text: "", rect: CGRect(x: 0.84, y: top+0.148, width: 0.034, height: 0.035), symbol: "rohlikPoint")) }
    return boxes
}

private func order(_ number: Int, name: String = "Jiří Novák") -> KXScanCard {
    KXScanCard(name: name, address: "Evropská \(number), Praha 160 00", bags: 2 + number % 4, tip: Int64(number % 3) * 1_000)
}

private func plan(_ count: Int) -> KXScanDraft {
    var result = KXScanDraft()
    result.count = String(count)
    result.acceptedCount = count
    result.acceptedDistance = 25
    result.planConfirmed = true
    return result
}

private func time(_ day: String, _ hour: Int, _ minute: Int) -> Date {
    Calendar.current.date(bySettingHour: hour, minute: minute, second: 0, of: KXScanCard.day(day)!)!
}

// Drive the production camera pipeline, including raw ordering observations that
// have not yet passed the multi-frame admission gate. No recognition logic here.
private func camera(_ raw: [KXScanCard], evidence: inout KXScanEvidence, draft: inout KXScanDraft,
                    existing: [Customer] = [], reconciling: Bool = false,
                    window: DateInterval? = nil, earlier: [Customer] = []) {
    let reading = raw.map { card -> KXScanCard in var copy = card; copy.id = UUID(); return copy }
    var stable = observed(reading)
    stable.cards = evidence.confirmed(reading)
    draft.receive(stable, existing: existing, counters: false, orders: true,
                  reconciling: reconciling, historyWindow: window, ordering: reading, earlier: earlier)
}

@main private struct CaptureChecks {
    static func main() throws {
        // Full cards, not just addresses; fields must not leak to the next client.
        let two = photo([
            "Historie zakázek 18", "Doručeno v 10:15", "Jiří Novák",
            "Evropská 15, Praha 160 00", "Tašky: A[2] C[1] F[0] [3]", "Dýško: 40 Kč",
            "Doručeno v 10:27", "Anna Dvořáková", "Bělohorská 20, Praha 169 00",
            "Tašky: A[1] C[0] F[1] [2]", "Dýško: 0 Kč", "Historie zakázek"
        ])
        check(two.cards.count == 2, "two real cards must be read")
        check(two.cards[0].name == "Jiří Novák" && two.cards[1].name == "Anna Dvořáková", "names stay in their cards")
        check(two.cards[0].bags == 3 && two.cards[1].bags == 2, "bags do not cross card boundaries")
        check(two.cards[0].tip == 4_000 && two.cards[1].tip == 0, "zero and nonzero tips retain their client")
        check(two.cards[0].completedMinute == 615 && two.cards[1].completedMinute == 627, "actual history times retained")
        check(two.frames.count == 2, "one full rectangle per recognized card")
        check(two.frames[0].minY <= 0.085 && two.frames[0].maxY >= 0.29, "frame includes delivery time, name and final details")
        check(two.frames[0].maxY < two.frames[1].minY, "adjacent rectangles do not overlap")

        let noise = photo(["Historie zakázek 43", "Zbýv. zakázek 18", "Zbývající trasa 25 km", "Doručeno 18", "Celkem 43", "Order history 22", "История заказов 43"])
        check(noise.cards.isEmpty, "headings/counters/navigation are not orders")
        check(noise.orders == 18 && noise.kilometers == 25, "counter scan remains available")
        let partial = photo(["Jan Dvořák", "Bělohorská 14, Praha 169 00", "Dýško: 0 Kč"])
        check(partial.cards.count == 1 && partial.cards[0].bags == nil && partial.cards[0].tip == 0, "unknown bags must not become zero or discard the card")
        let blankTip = photo(["Jan Dvořák", "Bělohorská 14, Praha 169 00", "Tašky: 3", "Cena: 450 Kč"])
        check(blankTip.cards.count == 1 && blankTip.cards[0].tip == nil, "price is not a tip")
        let zeroBags = photo(["Jan Dvořák", "Bělohorská 14, Praha 169 00", "Tašky: A[0] C[0] F[0] [0]", "Dýško: 0 Kč"])
        check(zeroBags.cards.first?.bags == 0, "explicit zero bags is known zero")

        let columns = KXScanBatch(boxes:
            courierCard(top: 0.04, name: "▲ Simona Testová", address: "Zkušební 21, Testov 10000", clock: "17:42") +
            courierCard(top: 0.38, name: "△ Vzorové Služby s.r.o.", address: "Modelová 8, Testov 10000", clock: "17:35", price: "846,50 Kč", tip: "0,00 Kč", bags: "A(0) - C(7) - F(0) - (7)"))
        check(columns.cards.count == 2, "real two-column geometry returns exactly two customer cards")
        check(columns.cards.map(\.name) == ["Simona Testová","Vzorové Služby s.r.o."], "warning glyphs are removed while company suffixes survive")
        check(columns.cards.map(\.tip) == [2_500,0] && columns.cards.map(\.bags) == [8,7], "tilted price and tip columns do not assign Cena as Dýško")
        check(columns.cards.map(\.completedDay) == ["2026-12-30","2026-12-30"] && columns.cards.map(\.completedMinute) == [1062,1055], "left delivered timestamps remain separate from the planned right-hand window")
        check(columns.cards.allSatisfy { $0.window == "18:00 - 19:00" && $0.isRohlikPoint == nil }, "planned windows and absent locker symbols remain independent fields")
        let joinedHeader = photo(["Doručeno v Objednáno na", "30. 12. 2026 17:42 18:00 - 19:00", "Simona Testová",
                                  "Zkušební 21, Testov 10000", "Tašky: A(3) - C(4) - F(1) - (8)", "Dýško: 25 Kč"])
        check(joinedHeader.cards.count == 1 && joinedHeader.cards[0].completedDay == "2026-12-30" && joinedHeader.cards[0].completedMinute == 1062,
              "Vision merging the two column captions still preserves the delivered timestamp")
        let plannedOnly = KXScanBatch(boxes: courierCard(top: 0.04, name: "Simona Testová", address: "Zkušební 21, Testov 10000", clock: "18:00", history: false))
        check(plannedOnly.cards.count == 1 && plannedOnly.cards[0].completedMinute == nil && plannedOnly.cards[0].completedDay == nil,
              "planned arrival and the end of its time window are never a delivery timestamp")
        func grid(_ text: String, _ x: Double, _ y: Double, _ width: Double = 0.17) -> KXBox {
            KXBox(text: text, rect: CGRect(x: x, y: y, width: width, height: 0.025))
        }
        let counters = KXScanBatch(boxes: [
            grid("Sklad",0.05,0.08),grid("Teplota",0.29,0.08),grid("Zbývající",0.53,0.08),grid("Čas do příjezdu",0.77,0.08),
            grid("trasa",0.53,0.112),grid("44 km",0.55,0.15,0.13),grid("03:18",0.79,0.15,0.13),
            grid("Zbýv. zakázek",0.05,0.23),grid("Odjetých kol",0.29,0.23),grid("Odchylka od plánu",0.53,0.23),grid("K další zakázce",0.77,0.23),
            grid("18",0.105,0.28,0.06),grid("3",0.35,0.28,0.05),grid("00:22",0.56,0.28,0.13),grid("00:27",0.79,0.28,0.13)
        ])
        check(counters.orders == 18 && counters.kilometers == 44 && counters.cards.isEmpty,
              "dashboard values are paired spatially with their captions across four columns")

        let sameRowCounter = KXScanBatch(boxes: [
            grid("Zbýv. zakázek",0.05,0.08,0.34),grid("18",0.42,0.08,0.08),
            grid("Zbývající trasa",0.05,0.16,0.34),grid("44 km",0.42,0.16,0.15)
        ])
        check(sameRowCounter.orders == 18 && sameRowCounter.kilometers == 44,
              "separate Vision boxes on one row retain a nearby caption-value pair")
        let foreignColumn = KXScanBatch(boxes: [grid("Zbýv. zakázek",0.05,0.23),grid("18",0.75,0.28,0.06)])
        check(foreignColumn.orders == nil, "a cropped counter cannot borrow another column's number")
        let obstructedRow = KXScanBatch(boxes: [
            grid("Zbýv. zakázek",0.05,0.08,0.34),grid("Teplota",0.40,0.08,0.06),grid("18",0.47,0.08,0.06)
        ])
        check(obstructedRow.orders == nil, "a different intervening caption prevents same-row counter borrowing")
        let unrelatedCounters = photo(["Historie zakázek 43", "43 orders", "История заказов 43", "K další zakázce 7 km"])
        check(unrelatedCounters.orders == nil && unrelatedCounters.kilometers == nil,
              "history totals and a navigation distance are not the route norm")
        let conflictingCounters = photo(["Zbýv. zakázek 18", "Zbýv. zakázek 19",
                                         "Zbývající trasa 25 km", "Zbývající trasa 44 km"])
        check(conflictingCounters.orders == nil && conflictingCounters.kilometers == nil,
              "different explicitly labelled values remain unresolved rather than selecting the first")
        check(photo(["Zbýv. zakázek 18,5"]).orders == nil, "a fractional OCR value cannot be truncated into a whole-order norm")

        // The camera uses this production completion gate; a saved draft, one
        // frame, or a duplicate publication of that frame cannot close it.
        var oldPlan = plan(77); oldPlan.distance = "99"
        var counterEvidence = KXScanPlanEvidence()
        check(counterEvidence.reading() == nil && counterEvidence.reading(skippingKilometers: true) == nil,
              "saved count and kilometers do not count as evidence in a new camera session")
        let firstCounterFrame = dashboard(18,44)
        counterEvidence.observe(firstCounterFrame)
        counterEvidence.observe(firstCounterFrame)
        check(counterEvidence.reading() == nil, "publishing one frame twice is still one observation")
        counterEvidence.observe(dashboard(18,44))
        check(counterEvidence.reading() == KXScanPlanReading(orders: 18, kilometers: 44),
              "two independent matching dashboard frames complete the scan")
        counterEvidence.reading()!.apply(to: &oldPlan)
        check(oldPlan.count == "18" && Double(oldPlan.distance) == 44 && !oldPlan.planReady,
              "the complete current reading replaces stale fields and returns to explicit plan review")

        var countOnly = KXScanPlanEvidence()
        countOnly.observe(dashboard(18,nil)); countOnly.observe(dashboard(18,nil))
        check(countOnly.orders == 18 && countOnly.reading() == nil,
              "confirmed count alone never auto-completes the kilometer step")
        let skippedDistance = countOnly.reading(skippingKilometers: true)
        check(skippedDistance == KXScanPlanReading(orders: 18, kilometers: nil),
              "a deliberate kilometer skip still requires a freshly confirmed count")
        oldPlan.distance = "99"
        skippedDistance!.apply(to: &oldPlan)
        check(oldPlan.distance.isEmpty && !oldPlan.planReady, "skip clears old kilometers without turning them into zero")
        for _ in 0..<4 { countOnly.observe(dashboard(nil,nil)) }
        check(countOnly.reading(skippingKilometers: true) == nil, "old observations expire when the dashboard leaves the camera")

        var changedCounter = KXScanPlanEvidence()
        changedCounter.observe(dashboard(18,25)); changedCounter.observe(dashboard(18,nil))
        changedCounter.observe(dashboard(nil,25))
        check(changedCounter.reading() == nil, "both fields must be visible in the completing frame")
        changedCounter.observe(dashboard(20,nil)); changedCounter.observe(dashboard(20,nil))
        check(changedCounter.orders == 20 && changedCounter.kilometers == nil && changedCounter.reading() == nil,
              "a new norm discards kilometers observed for the previous norm")
        changedCounter.observe(dashboard(20,80)); changedCounter.observe(dashboard(20,80))
        check(changedCounter.reading() == KXScanPlanReading(orders: 20, kilometers: 80),
              "the changed norm completes only after its own kilometers are confirmed")
        var changingDistance = KXScanPlanEvidence()
        changingDistance.observe(dashboard(18,25)); changingDistance.observe(dashboard(18,44))
        changingDistance.observe(dashboard(18,44)); changingDistance.observe(dashboard(18,44))
        check(changingDistance.reading() == nil, "a conflicting distance blocks completion while it remains recent")
        changingDistance.observe(dashboard(18,44))
        check(changingDistance.reading() == KXScanPlanReading(orders: 18, kilometers: 44),
              "consistent fresh readings can replace an expired contradictory observation")
        var lowQualityCounter = KXScanPlanEvidence()
        lowQualityCounter.observe(dashboard(18,44,quality: 0.2)); lowQualityCounter.observe(dashboard(18,44,quality: 0.2))
        check(lowQualityCounter.reading() == nil && lowQualityCounter.reading(skippingKilometers: true) == nil,
              "low-confidence frames cannot finish or enable the counter skip")
        var invalidCounter = KXScanPlanEvidence()
        invalidCounter.observe(dashboard(251,44)); invalidCounter.observe(dashboard(251,44))
        check(invalidCounter.reading() == nil, "out-of-range counts cannot complete the scan")

        // Optional initial-list tips are retained as unknown, while history
        // uses the same identities but requires an explicit confirmed amount.
        var withoutTip = order(201); withoutTip.tip = nil
        var withZeroTip = order(202); withZeroTip.tip = 0
        var withPositiveTip = order(203); withPositiveTip.tip = 4_500
        let mixedTipCards = [withoutTip,withZeroTip,withPositiveTip]
        var initialList = plan(3), initialEvidence = KXScanEvidence()
        camera(mixedTipCards, evidence: &initialEvidence, draft: &initialList)
        camera(mixedTipCards, evidence: &initialEvidence, draft: &initialList)
        camera(mixedTipCards, evidence: &initialEvidence, draft: &initialList)
        check(initialList.cards.count == 3 && initialList.newCount == 3 && initialList.held.isEmpty,
              "complete initial-list identities are admitted without requiring every tip")
        check(initialList.cards.map(\.tip) == [nil,0,4_500], "unknown, explicit zero and positive initial tips remain distinct")
        let mixedSaved = mixedTipCards.map { Customer(address: $0.address, name: $0.name, bags: $0.bags!, tip: 9_000) }
        var mixedHistory = KXScanDraft(), mixedHistoryEvidence = KXScanEvidence()
        camera(mixedTipCards, evidence: &mixedHistoryEvidence, draft: &mixedHistory, existing: mixedSaved, reconciling: true)
        camera(mixedTipCards, evidence: &mixedHistoryEvidence, draft: &mixedHistory, existing: mixedSaved, reconciling: true)
        check(mixedHistory.acceptedIndex(for: withoutTip, existing: mixedSaved, reconciling: true) == nil,
              "a history card with unread tips is not marked reconciled")
        check(mixedHistory.cards.contains(where: { $0.updateID == mixedSaved[0].id && $0.tip == nil }),
              "history cannot inherit a stored amount or manufacture zero for unread tips")
        check(mixedHistory.acceptedIndex(for: withZeroTip, existing: mixedSaved, reconciling: true) != nil &&
              mixedHistory.acceptedIndex(for: withPositiveTip, existing: mixedSaved, reconciling: true) != nil,
              "history still accepts two explicitly confirmed zero and positive amounts")

        let pointScreen = KXScanBatch(boxes:
            courierCard(top: 0.04, name: "Alice Testová", address: "Modelová 70, Testov 10000", clock: "17:42", tip: "0,00 Kč", bags: "A(7) - C(3) - F(0) - (10)", point: true) +
            courierCard(top: 0.38, name: "Boris Ukázkový", address: "Modelová 70, Testov 10000", clock: "17:35", tip: "0,00 Kč", bags: "A(5) - C(5) - F(0) - (10)", point: true))
        check(pointScreen.cards.count == 2 && pointScreen.cards.allSatisfy { $0.isRohlikPoint == true && $0.bags == 10 && $0.tip == 0 },
              "each locker marker belongs to its own complete Point customer card")
        var noLockerBoxes = courierCard(top: 0.22, name: "Simona Testová", address: "Zkušební 21, Testov 10000", clock: "17:42")
        noLockerBoxes.append(KXBox(text: "",rect: CGRect(x: 0.84, y: 0.05, width: 0.034, height: 0.035),symbol: "rohlikPoint"))
        let croppedPrevious = KXScanBatch(boxes: noLockerBoxes)
        check(croppedPrevious.cards.count == 1 && croppedPrevious.cards[0].isRohlikPoint == nil,
              "a locker marker belonging to the cropped preceding card is not assigned to the next client")

        var eighteen = plan(18)
        for i in 1...18 { eighteen.receive(observed([order(i)]), existing: [], counters: false, orders: true, expected: 18) }
        for frame in 0..<25 {
            var duplicate = order(frame % 18 + 1, name: frame.isMultiple(of: 2) ? "Jiri Novak" : "Jiří Nôvák")
            duplicate.address = duplicate.address.folding(options: [.diacriticInsensitive], locale: Locale(identifier: "cs_CZ"))
            eighteen.receive(observed([duplicate]), existing: [], counters: false, orders: true, expected: 18)
        }
        check(eighteen.cards.count == 18 && eighteen.newCount == 18, "18 orders plus 25 duplicate sightings never becomes 43")
        check(eighteen.held.isEmpty, "accent-only repeats should merge without manual noise")
        check(eighteen.planned == 18, "OCR never raises the courier's accepted norm")
        let extra = order(99)
        eighteen.receive(observed([extra]), existing: [], counters: false, orders: true, expected: 18)
        check(eighteen.cards.count == 18 && eighteen.held.count == 1, "over-limit evidence is retained for explicit review")
        check(eighteen.acceptReviewed(extra, existing: [], reconciling: false, limit: 18) != nil, "manual acceptance cannot bypass the cap")
        check(eighteen.cards.count == 18 && eighteen.held.count == 1, "failed admission leaves accepted and held data intact")
        check(eighteen.acceptReviewed(extra, existing: [], reconciling: false, limit: 19) == nil, "an explicit increased norm permits a reviewed extra order")
        check(eighteen.cards.count == 19 && eighteen.held.isEmpty, "reviewed card moves from held to accepted once")

        var missing = plan(18)
        var first = order(1); first.bags = nil; first.tip = nil
        missing.receive(observed([first]), existing: [], counters: false, orders: true)
        missing.receive(observed([order(1)]), existing: [], counters: false, orders: true)
        check(missing.cards.count == 1 && missing.cards[0].bags == order(1).bags && missing.cards[0].tip == order(1).tip, "partial fields enrich one identity")
        var changed = order(1); changed.tip = 9_900
        missing.receive(observed([changed]), existing: [], counters: false, orders: true)
        check(missing.cards.count == 1 && missing.cards[0].conflicting, "conflicting readings require review instead of creating duplicates")
        check(KXScanCard.addressMatches("Evropská 15", "Evropská 15, Praha 160 00"), "clipped address can enrich")
        check(!KXScanCard.addressMatches("Hlavní 15, Praha", "Hlavní 15, Brno"), "different explicit towns never collapse")

        // History uses address/identity, never final tip as an identity key.
        let saved = Customer(address: "Evropská 15, Praha 160 00", name: "Jiří Novák", bags: 3, tip: 0)
        let window = DateInterval(start: time("2026-12-30", 10, 0), end: time("2026-12-30", 15, 0))
        var historyCard = order(15); historyCard.bags = 3; historyCard.tip = 7_000
        historyCard.completedDay = "2026-12-30"; historyCard.completedMinute = 675
        var history = KXScanDraft()
        history.receive(observed([historyCard]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(history.cards.count == 1 && history.cards[0].updateID == saved.id && history.newCount == 0, "history updates the preexisting zero-tip customer")
        history.receive(observed([order(99)]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(history.cards.count == 1 && history.held.isEmpty && history.newCount == 0, "unrelated history is ignored and cannot add or block route orders")
        check(history.acceptReviewed(order(99), existing: [saved], reconciling: true, limit: 18) != nil, "manual history entry cannot insert a new route order")
        let sameHouse = Customer(address: saved.address, name: saved.displayName, bags: 3, tip: 900)
        var ambiguous = KXScanDraft()
        ambiguous.receive(observed([historyCard]), existing: [saved,sameHouse], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(ambiguous.cards.isEmpty && ambiguous.held.count == 1, "ambiguous history match requires explicit selection")
        var selected = ambiguous.held[0]; selected.updateID = saved.id
        check(ambiguous.acceptReviewed(selected, existing: [saved,sameHouse], reconciling: true, limit: 18, historyWindow: window) == nil, "manual disambiguation can select an existing order")
        check(ambiguous.newCount == 0 && ambiguous.cards.count == 1 && ambiguous.held.isEmpty, "disambiguation never produces an addition")

        // Different existing IDs and names never waive address + bags + final-tip identity.
        let neighbor = Customer(address: saved.address, name: "Anna Dvořáková", bags: 3, tip: 900)
        var neighborHistory = historyCard; neighborHistory.id = UUID(); neighborHistory.name = "Anna Dvořáková"
        var converging = KXScanDraft()
        converging.receive(observed([historyCard,neighborHistory]), existing: [saved,neighbor], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(converging.cards.count == 1 && converging.held.count == 1 && converging.newCount == 0, "two history IDs converging on one identity are held as a duplicate")
        var firstUpdate = historyCard; firstUpdate.updateID = saved.id
        var secondUpdate = neighborHistory; secondUpdate.updateID = neighbor.id
        var legacyDuplicate = KXScanDraft(); legacyDuplicate.cards = [firstUpdate,secondUpdate]
        check(legacyDuplicate.duplicateIssue(existing: [saved,neighbor]) != nil, "save validation catches equal final identities across different update IDs")
        firstUpdate.tip = 900; secondUpdate.tip = 0
        var swapped = KXScanDraft(); swapped.cards = [firstUpdate,secondUpdate]
        check(swapped.duplicateIssue(existing: [saved,neighbor]) == nil, "simultaneous nonduplicate changes compare resulting rows, not stale old tips")
        var unchangedCollision = KXScanDraft(); unchangedCollision.cards = [firstUpdate]
        check(unchangedCollision.duplicateIssue(existing: [saved,neighbor]) != nil, "an update cannot collide with an untouched saved row")

        // Explicit contradictions stay blocked; an optional/cropped header is not a rejection.
        let dated = photo(["Doručeno v 30.12.2026 11:15", "Jiří Novák", "Evropská 15, Praha 160 00", "Tašky: 3", "Dýško: 70 Kč"])
        check(dated.cards.first?.completedDay == "2026-12-30" && dated.cards.first?.completedMinute == 675, "explicit delivery date is retained")
        check(dated.cards[0].explicitCompletion() == time("2026-12-30", 11, 15), "actual date and minute produce the timestamp")
        let splitDate = photo(["Doručeno v", "30. 12. 2026", "11:15", "Jiří Novák",
                               "Evropská 15, Praha 160 00", "Tašky: 3", "Dýško: 70 Kč"])
        check(splitDate.cards.count == 1 && splitDate.cards[0].completedDay == "2026-12-30" &&
              splitDate.cards[0].completedMinute == 675, "split Czech delivery header retains the full date and clock")
        check(splitDate.frames[0].minY <= 0.04, "full-card rectangle includes all split header rows")
        var yesterday = historyCard; yesterday.completedDay = "2026-12-29"
        var oldHistory = KXScanDraft()
        oldHistory.receive(observed([yesterday]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(oldHistory.cards.isEmpty && oldHistory.held.count == 1, "old event stays held even when identity matches")
        check(oldHistory.acceptReviewed(oldHistory.held[0], existing: [saved], reconciling: true, limit: 18, historyWindow: window) != nil, "old explicit date must be corrected before manual confirmation")
        var future = historyCard; future.completedMinute = 960
        check(future.historyProblem(in: window) != nil, "delivery after the current time is not accepted")
        var early = historyCard; early.completedMinute = 590
        check(early.historyProblem(in: window) != nil, "an explicit narrow interval still rejects earlier deliveries")
        let shiftWindow = KXScanDraft.historyInterval(shiftDay: time("2026-12-30", 0, 0),
                         startedAt: time("2026-12-30", 10, 0), now: time("2026-12-30", 15, 0))
        check(shiftWindow?.start == time("2026-12-30", 0, 0) && early.historyProblem(in: shiftWindow) == nil,
              "a late Start tap does not reject a real delivery earlier during the same shift day")
        check(yesterday.historyProblem(in: shiftWindow) != nil && future.historyProblem(in: shiftWindow) != nil,
              "shift window still rejects an explicit previous day and future time")
        var departureMinute = historyCard; departureMinute.completedMinute = 600
        let preciseWindow = DateInterval(start: window.start.addingTimeInterval(20), end: window.end)
        check(departureMinute.historyProblem(in: preciseWindow) == nil, "history has minute precision, so seconds within the departure minute are tolerated")
        var noDate = historyCard; noDate.completedDay = nil
        var undated = KXScanDraft()
        undated.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(undated.cards.count == 1 && undated.held.isEmpty && undated.cards[0].updateID == saved.id,
              "a unique customer with a cropped date is accepted without manual matching")
        undated.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(undated.cards.count == 1 && undated.held.isEmpty, "cropped date on repeated frames does not reopen manual review")
        var laterComplete = KXScanDraft()
        laterComplete.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        laterComplete.receive(observed([historyCard]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(laterComplete.cards.count == 1 && laterComplete.held.isEmpty, "fully read date resolves its earlier cropped evidence")
        let overnight = DateInterval(start: time("2026-12-30", 23, 0), end: time("2026-12-31", 1, 0))
        var midnight = historyCard; midnight.completedDay = "2026-12-31"; midnight.completedMinute = 30
        check(midnight.historyProblem(in: overnight) == nil, "a route spanning midnight accepts next-day delivery")
        midnight.completedDay = nil
        check(midnight.historyProblem(in: overnight) == nil, "a compatible clock can resolve across midnight without a printed date")
        check(midnight.possibleCompletions(in: overnight) == [time("2026-12-31", 0, 30)], "inferred day uses the actual route interval, not shift midnight")
        midnight.completedDay = "2026-02-30"
        check(midnight.explicitCompletion() == nil && midnight.historyProblem(in: overnight) != nil, "invalid calendar dates never roll into another month")
        var missingStamp = historyCard; missingStamp.completedMinute = nil; missingStamp.completedDay = nil
        check(missingStamp.explicitCompletion() == nil && missingStamp.possibleCompletions(in: window).isEmpty, "unread time never invents deliveredAt")
        var noHeader = KXScanDraft()
        noHeader.receive(observed([missingStamp]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(noHeader.cards.count == 1 && noHeader.newCount == 0 && noHeader.held.isEmpty,
              "name/address/bags identify history even when the complete delivery header is cropped")
        let severalDays = DateInterval(start: time("2026-12-30", 0, 0), end: time("2026-12-31", 15, 0))
        check(noDate.possibleCompletions(in: severalDays).count == 2 && noDate.explicitCompletion() == nil,
              "multiple plausible days remain unresolved timestamps rather than fabricated dates")

        // Missing optional fields are not contradictions; explicit contradictions are.
        var cropped = historyCard
        cropped.name = "Novak"; cropped.address = "Evropska 15"; cropped.cargo = ""
        cropped.completedDay = nil; cropped.completedMinute = nil
        check(KXScanDraft.matchingCustomer(cropped, in: [saved])?.id == saved.id,
              "a unique surname with Czech diacritics omitted and a clipped town still identifies the saved order")
        var noBags = historyCard; noBags.bags = nil; noBags.completedDay = nil; noBags.completedMinute = nil
        check(KXScanDraft.matchingCustomer(noBags, in: [saved])?.id == saved.id,
              "unknown bags do not force a known full-name/address customer into manual matching")
        let cargoOrder = Customer(address: saved.address, name: saved.displayName, bags: 3, tip: 0, cargo: "AB-123")
        var cargoCard = historyCard; cargoCard.cargo = "AB123"
        check(KXScanDraft.matchingCustomer(cargoCard, in: [cargoOrder])?.id == cargoOrder.id, "normalised cargo corroborates identity")
        cargoCard.bags = 8
        check(KXScanDraft.matchingCustomer(cargoCard, in: [cargoOrder]) == nil, "matching cargo cannot override explicitly conflicting bags")
        cargoCard.bags = 3; cargoCard.name = "Petr Svoboda"
        check(KXScanDraft.matchingCustomer(cargoCard, in: [cargoOrder]) == nil, "matching cargo cannot override a different known recipient")
        cargoCard.name = saved.displayName; cargoCard.cargo = "AB999"
        check(KXScanDraft.matchingCustomer(cargoCard, in: [cargoOrder]) == nil, "conflicting known cargo rejects even an otherwise matching name/address")

        // Repeat deliveries to the same person on another route need corroboration.
        let previousVisit = Customer(address: saved.address, name: saved.displayName, bags: 3, tip: 0,
                                     deliveredAt: time("2026-12-30", 9, 0))
        var repeatVisit = KXScanDraft()
        repeatVisit.receive(observed([missingStamp]), existing: [saved], counters: false, orders: true,
                            reconciling: true, historyWindow: shiftWindow, earlier: [previousVisit])
        check(repeatVisit.cards.isEmpty && repeatVisit.held.count == 1, "same client in an earlier route cannot be guessed from an undated crop")
        check(repeatVisit.acceptReviewed(repeatVisit.held[0], existing: [saved], reconciling: true,
                                        limit: 18, historyWindow: shiftWindow, earlier: [previousVisit]) == nil,
              "explicit review can confirm an otherwise uncertain repeat visit")
        repeatVisit.receive(observed([missingStamp]), existing: [saved], counters: false, orders: true,
                            reconciling: true, historyWindow: shiftWindow, earlier: [previousVisit])
        check(repeatVisit.cards.count == 1 && repeatVisit.held.isEmpty, "reviewed repeat crop does not reopen endlessly")
        check(KXScanDraft.earlierHistoryProblem(historyCard, earlier: [previousVisit], window: shiftWindow) == nil,
              "a later real delivery time disambiguates the next route")
        var oldVisit = historyCard; oldVisit.completedMinute = 540
        check(KXScanDraft.earlierHistoryProblem(oldVisit, earlier: [previousVisit], window: shiftWindow) != nil,
              "an already used delivery minute cannot verify the next route")
        check(KXScanDraft.earlierHistoryProblem(oldVisit, earlier: [previousVisit], window: shiftWindow, allowUncertain: true) != nil,
              "manual uncertain confirmation cannot waive explicit previous-route time evidence")

        // Re-reading complete customers must resolve provisional anonymous crops.
        let jan = Customer(address: "Hlavní 20, Praha", name: "Jan Novák", bags: 3, tip: 0)
        let petr = Customer(address: jan.address, name: "Petr Svoboda", bags: 4, tip: 0)
        let anonymous = KXScanCard(address: jan.address, tip: 0)
        let janCard = KXScanCard(name: jan.displayName, address: jan.address, bags: 3, tip: 0)
        let petrCard = KXScanCard(name: petr.displayName, address: petr.address, bags: 4, tip: 0)
        var recovered = KXScanDraft(), recoveredEvidence = KXScanEvidence()
        for reading in [[anonymous], [anonymous], [janCard,petrCard], [janCard,petrCard]] {
            camera(reading, evidence: &recoveredEvidence, draft: &recovered, existing: [jan,petr], reconciling: true, window: window)
        }
        check(recovered.cards.count == 2 && Set(recovered.cards.compactMap(\.updateID)) == Set([jan.id,petr.id]) && recovered.held.isEmpty,
              "complete same-house history resolves the earlier anonymous crop without stale blocking held rows")
        var persistedCrop = KXScanDraft()
        persistedCrop.hold(anonymous, reason: "Older ambiguous reading")
        persistedCrop.receive(observed([janCard,petrCard]), existing: [jan,petr], counters: false, orders: true,
                              reconciling: true, historyWindow: window)
        check(persistedCrop.cards.count == 2 && persistedCrop.held.isEmpty, "old cached anonymous evidence can also be resolved")

        // 4.1.1 cached unrelated history in held. Reopening an already checked
        // draft must revalidate that automatic evidence without another scan.
        var oldUnrelated = order(99, name: "Tomáš Král"); oldUnrelated.completedDay = "2026-12-29"
        var acceptedHistory = historyCard; acceptedHistory.updateID = saved.id
        var legacyHistory = KXScanDraft()
        legacyHistory.cards = [acceptedHistory]
        legacyHistory.hold(oldUnrelated, reason: "Нет однозначного совпадения в этой трассе. Выберите заказ вручную.")
        let persistedHistory = try JSONEncoder().encode(legacyHistory)
        var migratedHistory = try JSONDecoder().decode(KXScanDraft.self, from: persistedHistory)
        migratedHistory.revalidateHistory(existing: [saved], window: window)
        check(migratedHistory.held.isEmpty && migratedHistory.cards == [acceptedHistory] && migratedHistory.newCount == 0,
              "restored unrelated automatic history cannot block an already accepted reconciliation")
        var waitingForQuery = try JSONDecoder().decode(KXScanDraft.self, from: persistedHistory)
        waitingForQuery.revalidateHistory(existing: [], window: window)
        check(waitingForQuery.held.count == 1, "an initially empty customer query does not erase persisted evidence")
        waitingForQuery.receive(observed([historyCard]), existing: [saved], counters: false, orders: true,
                                reconciling: true, historyWindow: window)
        check(waitingForQuery.held.isEmpty && waitingForQuery.cards.count == 1,
              "the next actual history reading revalidates the old unrelated evidence too")

        var manualUnrelated = order(91); manualUnrelated.manual = true
        var editedUnrelated = order(92); editedUnrelated.edited = true
        var knownBagConflict = historyCard; knownBagConflict.bags = 99
        var linkedUnrelated = order(93); linkedUnrelated.updateID = saved.id
        var knownDateConflict = historyCard; knownDateConflict.completedDay = "2026-12-29"
        var nearAddress = historyCard; nearAddress.address = "Evropksá 15, Praha 160 00"
        let protectedEvidence = [manualUnrelated,editedUnrelated,knownBagConflict,linkedUnrelated,knownDateConflict,nearAddress]
        var guardedMigration = KXScanDraft(); guardedMigration.heldCards = protectedEvidence
        guardedMigration.revalidateHistory(existing: [saved], window: window)
        check(guardedMigration.held == protectedEvidence,
              "migration retains manual edits, explicit links, known-address conflicts and close OCR repeats")

        // Raw camera order survives delayed acceptance and loss of the visible anchor.
        let upper = order(51, name: "Adam Novák"), lower = order(52, name: "Eva Malá")
        var badUpper = upper; badUpper.bags = 8
        var late = plan(18), lateEvidence = KXScanEvidence()
        camera([upper,lower], evidence: &lateEvidence, draft: &late)
        camera([badUpper,lower], evidence: &lateEvidence, draft: &late)
        check(late.cards.map(\.key) == [lower.key], "only the stable lower client is accepted first")
        let beforeAcceptance = try JSONEncoder().encode(late)
        camera([upper], evidence: &lateEvidence, draft: &late)
        camera([upper], evidence: &lateEvidence, draft: &late)
        check(late.cards.map(\.key) == [upper.key,lower.key], "an upper client resolving after the lower anchor disappeared keeps original order")
        var restoredLate = try JSONDecoder().decode(KXScanDraft.self, from: beforeAcceptance)
        var restoredEvidence = KXScanEvidence()
        camera([upper], evidence: &restoredEvidence, draft: &restoredLate)
        camera([upper], evidence: &restoredEvidence, draft: &restoredLate)
        check(restoredLate.cards.map(\.key) == [upper.key,lower.key], "restoring the draft preserves order hints for a still-unaccepted upper customer")

        // The hints may insert a new row but never sort already accepted/manual rows.
        let middle = order(53, name: "Petr Novotný")
        var manualOrder = plan(18)
        manualOrder.receive(observed([upper,lower]), existing: [], counters: false, orders: true)
        manualOrder.cards.reverse()
        manualOrder.receive(observed([middle]), existing: [], counters: false, orders: true, ordering: [upper,middle,lower])
        check(manualOrder.cards.filter { $0.key != middle.key }.map(\.key) == [lower.key,upper.key],
              "old visual order cannot undo a manual rearrangement of accepted stops")
        manualOrder.receive(observed([upper,lower]), existing: [], counters: false, orders: true)
        check(manualOrder.cards.filter { $0.key != middle.key }.map(\.key) == [lower.key,upper.key],
              "rescanning accepted stops never reorders them")
        var sameHouseOrder = plan(18)
        sameHouseOrder.receive(observed([janCard,petrCard]), existing: [], counters: false, orders: true)
        check(sameHouseOrder.cards.count == 2 && sameHouseOrder.cards.map(\.name) == [jan.displayName,petr.displayName],
              "distinct named customers at one address remain separate order anchors")
        sameHouseOrder.receive(observed([petrCard,janCard]), existing: [], counters: false, orders: true)
        check(sameHouseOrder.cards.count == 2 && sameHouseOrder.cards.map(\.name) == [jan.displayName,petr.displayName],
              "a later reversed frame cannot merge or swap two named same-house stops")

        // A shared Point is not an ordinary address+bags+tips fingerprint.
        var pointCapture = plan(18), pointEvidence = KXScanEvidence()
        camera(pointScreen.cards, evidence: &pointEvidence, draft: &pointCapture)
        check(pointCapture.cards.isEmpty, "one visual locker reading is not yet a confirmed Point")
        camera(pointScreen.cards, evidence: &pointEvidence, draft: &pointCapture)
        check(pointCapture.cards.count == 2 && pointCapture.held.isEmpty && pointCapture.cards.allSatisfy { $0.isRohlikPoint == true },
              "two Point recipients with equal address bags10 and tips0 remain two separate orders")
        for _ in 0..<4 { camera(Array(pointScreen.cards.reversed()), evidence: &pointEvidence, draft: &pointCapture) }
        check(pointCapture.cards.count == 2 && pointCapture.held.isEmpty && pointCapture.planned == 18,
              "Point overlap and reverse scroll never create copies or change the norm")
        var separatePoint = plan(18), separatePointEvidence = KXScanEvidence()
        for card in pointScreen.cards {
            camera([card], evidence: &separatePointEvidence, draft: &separatePoint)
            camera([card], evidence: &separatePointEvidence, draft: &separatePoint)
        }
        check(separatePoint.cards.count == 2 && separatePoint.held.isEmpty, "Point customers read in separate views still keep independent identities")
        var anonymousPoint = pointScreen.cards[0]; anonymousPoint.name = ""
        var waitingPoint = plan(18), waitingPointEvidence = KXScanEvidence()
        camera([anonymousPoint], evidence: &waitingPointEvidence, draft: &waitingPoint)
        camera([anonymousPoint], evidence: &waitingPointEvidence, draft: &waitingPoint)
        check(waitingPoint.cards.isEmpty && waitingPoint.held.isEmpty, "a nameless Point card waits for recipient evidence instead of adding or merging")
        camera([pointScreen.cards[0]], evidence: &waitingPointEvidence, draft: &waitingPoint)
        check(waitingPoint.cards.isEmpty, "one later complete name does not yet resolve the anonymous Point crop")
        camera([pointScreen.cards[0]], evidence: &waitingPointEvidence, draft: &waitingPoint)
        check(waitingPoint.cards.count == 1 && waitingPoint.cards[0].isRohlikPoint == true,
              "two complete Point recipient readings resolve the earlier anonymous crop")
        var cargoPointA = anonymousPoint, cargoPointB = anonymousPoint
        cargoPointA.cargo = "POINT-101"; cargoPointB.cargo = "POINT-102"
        var cargoPointDraft = plan(18), cargoPointEvidence = KXScanEvidence()
        camera([cargoPointA,cargoPointB], evidence: &cargoPointEvidence, draft: &cargoPointDraft)
        camera([cargoPointA,cargoPointB], evidence: &cargoPointEvidence, draft: &cargoPointDraft)
        check(cargoPointDraft.cards.count == 2 && cargoPointDraft.held.isEmpty && cargoPointDraft.duplicateIssue(existing: []) == nil,
              "two explicit distinct Cargo IDs distinguish Point orders even when names are cropped")
        var missedMarker = pointScreen.cards[0]; missedMarker.isRohlikPoint = nil
        var markerEvidence = KXScanEvidence()
        _ = markerEvidence.confirmed([pointScreen.cards[0]])
        check(markerEvidence.confirmed([missedMarker]).isEmpty, "a single positive symbol is not enough even if text is stable")
        let markerConfirmed = markerEvidence.confirmed([pointScreen.cards[0]])
        check(markerConfirmed.count == 1 && markerConfirmed[0].isRohlikPoint == true, "two positive symbols can confirm a Point across one obscured frame")
        var spelling = pointScreen.cards[0]; spelling.name = "Testova Alice"
        check(pointScreen.cards[0].same(spelling), "recipient name order and diacritics do not duplicate a Point order")
        var ordinaryA = pointScreen.cards[0], ordinaryB = pointScreen.cards[1]
        ordinaryA.isRohlikPoint = nil; ordinaryB.isRohlikPoint = nil
        check(ordinaryA.same(ordinaryB), "ordinary address bags and tips deduplication remains unchanged")

        let pointSaved = pointScreen.cards.map { card in
            Customer(address: card.address, name: card.name, bags: 10, tip: 0, isRohlikPoint: true)
        }
        var pointHistory = KXScanDraft()
        let pointWindow = KXScanDraft.historyInterval(shiftDay: time("2026-12-30",0,0), startedAt: time("2026-12-30",17,50), now: time("2026-12-30",19,0))
        pointHistory.receive(pointScreen, existing: pointSaved, counters: false, orders: true, reconciling: true, historyWindow: pointWindow)
        check(pointHistory.cards.count == 2 && pointHistory.newCount == 0 && pointHistory.held.isEmpty && pointHistory.duplicateIssue(existing: pointSaved) == nil,
              "Point history updates both corresponding existing recipients without a duplicate or new delivery")
        var duplicatePoint = pointHistory.cards[0]; duplicatePoint.id = UUID(); duplicatePoint.updateID = nil
        var duplicatePointDraft = pointHistory; duplicatePointDraft.cards.append(duplicatePoint)
        check(duplicatePointDraft.duplicateIssue(existing: pointSaved) != nil, "the same Point recipient still cannot be paid twice")
        var missingPointRecipient = pointScreen.cards[0]; missingPointRecipient.name = ""
        var incompletePointDraft = plan(18); incompletePointDraft.cards = [missingPointRecipient]
        check(incompletePointDraft.duplicateIssue(existing: []) != nil, "a legacy nameless Point cannot bypass final recipient validation")
        var pointArchive = try JSONSerialization.jsonObject(with: JSONEncoder().encode(pointScreen.cards[0])) as! [String:Any]
        pointArchive.removeValue(forKey: "isRohlikPoint")
        let oldPointCard = try JSONDecoder().decode(KXScanCard.self, from: JSONSerialization.data(withJSONObject: pointArchive))
        check(oldPointCard.isRohlikPoint == nil, "old cached cards without the new Point field still decode")
        let persistedPointCard = try JSONDecoder().decode(KXScanCard.self, from: JSONEncoder().encode(pointScreen.cards[0]))
        check(persistedPointCard.isRohlikPoint == true,
              "a confirmed Point flag survives draft persistence")
        var knownPointFrame = pointScreen
        for index in knownPointFrame.cards.indices { knownPointFrame.cards[index].isRohlikPoint = nil }
        knownPointFrame.applyKnownPoints([AddressMark.canonical(pointScreen.cards[0].address)])
        var knownPointDraft = plan(18), knownPointEvidence = KXScanEvidence()
        camera(knownPointFrame.cards, evidence: &knownPointEvidence, draft: &knownPointDraft)
        camera(knownPointFrame.cards, evidence: &knownPointEvidence, draft: &knownPointDraft)
        check(knownPointDraft.cards.count == 2 && knownPointDraft.cards.allSatisfy { $0.isRohlikPoint == true },
              "a saved personal Point address preserves distinct recipients when the icon is cropped")
        let numbered = photo(["1. Adam Novák", "Testovací 21, Praha", "Tašky: 3", "Dýško: 0 Kč",
                              "[2] Eva Malá", "Ukázková 7, Praha", "Tašky: 4", "Dýško: 10 Kč"])
        check(numbered.cards.count == 2 && numbered.cards.map(\.sourcePosition) == [1,2], "printed source numbers are read independently of address house numbers")

        var evidence = KXScanEvidence()
        check(evidence.confirmed([order(1)]).isEmpty, "single unstable camera reading waits for confirmation")
        check(evidence.confirmed([order(1)]).count == 1, "two consecutive matching readings are accepted")
        for _ in 0..<4 { _ = evidence.confirmed([]) }
        check(evidence.confirmed([order(1)]).isEmpty, "disappearing evidence is reset")

        // A cropped amount between matching reads must not starve a valid client.
        var amount = historyCard; amount.tip = 4_000
        var croppedAmount = amount; croppedAmount.tip = nil
        var moneyEvidence = KXScanEvidence(), moneyDraft = KXScanDraft()
        for reading in [amount,croppedAmount,amount,croppedAmount] {
            camera([reading], evidence: &moneyEvidence, draft: &moneyDraft, existing: [saved], reconciling: true, window: window)
        }
        check(moneyDraft.cards.count == 1 && moneyDraft.cards[0].tip == 4_000 && moneyDraft.held.isEmpty,
              "two explicit equal amounts separated by an unread amount still verify the same customer")
        var conflictingAmount = amount; conflictingAmount.tip = 9_000
        var disputed = KXScanEvidence()
        _ = disputed.confirmed([amount])
        _ = disputed.confirmed([conflictingAmount])
        let unstableAmount = disputed.confirmed([amount])
        check(unstableAmount.allSatisfy { $0.tip == nil }, "alternating explicitly different amounts are never silently confirmed")
        var otherPerson = amount; otherPerson.name = "Anna Dvořáková"; otherPerson.bags = 5; otherPerson.tip = nil
        var separateMoney = KXScanEvidence()
        _ = separateMoney.confirmed([amount])
        _ = separateMoney.confirmed([otherPerson])
        let otherReading = separateMoney.confirmed([otherPerson])
        check(otherReading.count == 1 && otherReading[0].tip == nil, "a different same-house client cannot inherit another client's money")

        // New optional state does not destroy an older cached capture draft.
        let encoded = try JSONEncoder().encode(plan(18))
        var json = try JSONSerialization.jsonObject(with: encoded) as! [String:Any]
        for key in ["acceptedCount","acceptedDistance","planConfirmed","heldCards","ignoredReadings","orderHints"] { json.removeValue(forKey: key) }
        let legacy = try JSONDecoder().decode(KXScanDraft.self, from: JSONSerialization.data(withJSONObject: json))
        check(legacy.count == "18" && !legacy.planReady, "legacy draft is retained and requires explicit norm confirmation")

        // Home reads the same saved draft summary. Exercise decoding only; the
        // checks never inspect or modify the user's actual caches directory.
        var homeDraft = plan(2)
        var existingUpdate = order(303); existingUpdate.updateID = UUID()
        homeDraft.cards = [order(301),order(302),existingUpdate]
        homeDraft.heldCards = [order(304)]
        let homeData = try JSONEncoder().encode(homeDraft)
        let homeSummary = try KXScanDraftFiles.summarize(homeData)
        check(homeSummary == KXScanDraftFiles.Summary(newCount: 2, heldCount: 1),
              "Home counts new accepted orders separately from existing updates and held cards")
        var legacyHomeJSON = try JSONSerialization.jsonObject(with: homeData) as! [String:Any]
        for key in ["acceptedCount","acceptedDistance","planConfirmed","heldCards","ignoredReadings","orderHints"] {
            legacyHomeJSON.removeValue(forKey: key)
        }
        let legacyHome = try KXScanDraftFiles.summarize(JSONSerialization.data(withJSONObject: legacyHomeJSON))
        check(legacyHome == KXScanDraftFiles.Summary(newCount: 2, heldCount: 0),
              "legacy optional fields do not lose the saved new-order count")
        do {
            _ = try KXScanDraftFiles.summarize(Data("{ invalid draft }".utf8))
            fatalError("Capture regression: a corrupt draft must report a decoding failure, not zero orders")
        } catch is DecodingError { }
        print("Capture checks passed: Czech cards/geometry, norm18, counter completion, deduplication, optional initial tips/history fields, prior routes, late order anchors, money evidence, Home draft summaries and migration.")
    }
}
