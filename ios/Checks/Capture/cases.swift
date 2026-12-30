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
        check(history.cards.count == 1 && history.held.count == 1 && history.newCount == 0, "unmatched history is held, never inserted")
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

        // Old/future and undated history must not silently update a matching customer.
        let dated = photo(["Doručeno v 30.12.2026 11:15", "Jiří Novák", "Evropská 15, Praha 160 00", "Tašky: 3", "Dýško: 70 Kč"])
        check(dated.cards.first?.completedDay == "2026-12-30" && dated.cards.first?.completedMinute == 675, "explicit delivery date is retained")
        check(dated.cards[0].explicitCompletion() == time("2026-12-30", 11, 15), "actual date and minute produce the timestamp")
        var yesterday = historyCard; yesterday.completedDay = "2026-12-29"
        var oldHistory = KXScanDraft()
        oldHistory.receive(observed([yesterday]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(oldHistory.cards.isEmpty && oldHistory.held.count == 1, "old event stays held even when identity matches")
        check(oldHistory.acceptReviewed(oldHistory.held[0], existing: [saved], reconciling: true, limit: 18, historyWindow: window) != nil, "old explicit date must be corrected before manual confirmation")
        var future = historyCard; future.completedMinute = 960
        check(future.historyProblem(in: window) != nil, "delivery after the current time is not accepted")
        var early = historyCard; early.completedMinute = 590
        check(early.historyProblem(in: window) != nil, "delivery before departure is not accepted")
        var departureMinute = historyCard; departureMinute.completedMinute = 600
        let preciseWindow = DateInterval(start: window.start.addingTimeInterval(20), end: window.end)
        check(departureMinute.historyProblem(in: preciseWindow) == nil, "history has minute precision, so seconds within the departure minute are tolerated")
        var noDate = historyCard; noDate.completedDay = nil
        var undated = KXScanDraft()
        undated.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(undated.cards.isEmpty && undated.held.count == 1 && undated.held[0].updateID == saved.id, "cropped date retains suggested match for explicit review")
        check(undated.acceptReviewed(undated.held[0], existing: [saved], reconciling: true, limit: 18, historyWindow: window) == nil, "user can explicitly confirm a plausible undated match")
        undated.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(undated.cards.count == 1 && undated.held.isEmpty, "confirmed cropped card does not reopen on every frame")
        var laterComplete = KXScanDraft()
        laterComplete.receive(observed([noDate]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        laterComplete.receive(observed([historyCard]), existing: [saved], counters: false, orders: true, reconciling: true, historyWindow: window)
        check(laterComplete.cards.count == 1 && laterComplete.held.isEmpty, "fully read date resolves its earlier cropped evidence")
        let overnight = DateInterval(start: time("2026-12-30", 23, 0), end: time("2026-12-31", 1, 0))
        var midnight = historyCard; midnight.completedDay = "2026-12-31"; midnight.completedMinute = 30
        check(midnight.historyProblem(in: overnight) == nil, "a route spanning midnight accepts next-day delivery")
        midnight.completedDay = nil
        check(midnight.historyProblem(in: overnight) != nil, "missing date after midnight still requires confirmation")
        check(midnight.historyProblem(in: overnight, requireDate: false) == nil, "confirmed cropped time can resolve across midnight")
        check(midnight.possibleCompletions(in: overnight) == [time("2026-12-31", 0, 30)], "inferred day uses the actual route interval, not shift midnight")
        midnight.completedDay = "2026-02-30"
        check(midnight.explicitCompletion() == nil && midnight.historyProblem(in: overnight) != nil, "invalid calendar dates never roll into another month")
        var missingStamp = historyCard; missingStamp.completedMinute = nil; missingStamp.completedDay = nil
        check(missingStamp.explicitCompletion() == nil && missingStamp.possibleCompletions(in: window).isEmpty, "unread time never invents deliveredAt")

        var evidence = KXScanEvidence()
        check(evidence.confirmed([order(1)]).isEmpty, "single unstable camera reading waits for confirmation")
        check(evidence.confirmed([order(1)]).count == 1, "two consecutive matching readings are accepted")
        _ = evidence.confirmed([])
        check(evidence.confirmed([order(1)]).isEmpty, "disappearing evidence is reset")

        // New optional state does not destroy an older cached capture draft.
        let encoded = try JSONEncoder().encode(plan(18))
        var json = try JSONSerialization.jsonObject(with: encoded) as! [String:Any]
        for key in ["acceptedCount","acceptedDistance","planConfirmed","heldCards","ignoredReadings"] { json.removeValue(forKey: key) }
        let legacy = try JSONDecoder().decode(KXScanDraft.self, from: JSONSerialization.data(withJSONObject: json))
        check(legacy.count == "18" && !legacy.planReady, "legacy draft is retained and requires explicit norm confirmation")
        print("Capture checks passed: cards, fields, geometry, 18-order cap, duplicates, history and draft migration.")
    }
}
