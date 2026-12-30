// From ios/: xcrun swiftc App/TrainingQuestions.swift Checks/Training/main.swift -o /tmp/KurierXExam && /tmp/KurierXExam
// Reference: Android CzechExam V1. For each id 1 ... 100, java.util.Random(437831L * id + 21803)
// shuffles the 24 easy, 20 medium and 20 free entries, then shuffles choices in selection order.
import Foundation
import CryptoKit

var corpus = [String]()
var seen = Set<String>()
for id in 1...100 {
    let questions = TrainingQuestions.variant(id)
    precondition(questions.count == 20)
    precondition(Set(questions.map(\.prompt)).count == 20)
    for (index, q) in questions.enumerated() {
        precondition(q.correct(q.example))
        precondition(!q.correct(""))
        if index < 17 {
            precondition(q.choices.count == 3)
            precondition(q.choices.filter { q.correct($0) }.count == 1)
        } else {
            precondition(q.choices.isEmpty)
            let plain = q.example.folding(options:.diacriticInsensitive,locale:Locale(identifier:"cs_CZ"))
            precondition(q.correct("  " + plain.uppercased() + "! "))
            precondition(!q.correct("-30 Kč"))
        }
        seen.insert(q.prompt)
        corpus.append(([q.prompt,q.example] + q.choices).joined(separator:"\t"))
    }
}
precondition(seen.count == 64)
precondition(TrainingQuestions.variant(0).isEmpty)
precondition(TrainingQuestions.variant(101).isEmpty)
let digest = SHA256.hash(data:Data(corpus.joined(separator:"\n").utf8)).map { String(format:"%02x",$0) }.joined()
precondition(digest == "873b7e4ddd982a8f9f546b7dff4dcb4e0dcd34e2f87bb70d1c1a812bb1b04f04", "Question or choice order differs from CzechExam V1")
print("CzechExam V1 · 100 variants · 2,000 question checks passed")
