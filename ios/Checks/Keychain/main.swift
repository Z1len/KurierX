// Decode deterministic Security results only. Never read or write the Keychain.
private func require(_ condition: Bool, _ message: String) {
  if !condition { fatalError(message) }
}

private func expectReadError(
  _ expected: KeychainStore.ReadError,
  status: OSStatus,
  result: AnyObject?,
  _ message: String
) {
  do {
    _ = try KeychainStore.decodeReadResult(status: status, result: result)
    fatalError("\(message): an access or decoding error must not become a missing item")
  } catch let error as KeychainStore.ReadError {
    require(error == expected, "\(message): preserve the exact read error")
  } catch {
    fatalError("\(message): unexpected error type \(type(of: error))")
  }
}

@main
struct KeychainReadChecks {
  static func main() throws {
    let text = "UTF-8 check: Čeština · Русский 🚚"
    let bytes = Data(text.utf8) as NSData
    let decoded = try KeychainStore.decodeReadResult(status: errSecSuccess, result: bytes)
    require(decoded == text, "A successful UTF-8 read must preserve the complete value")

    let empty = try KeychainStore.decodeReadResult(status: errSecSuccess, result: NSData())
    require(empty == "", "An empty but valid value is distinct from a missing item")

    let missing = try KeychainStore.decodeReadResult(status: errSecItemNotFound, result: nil)
    require(missing == nil, "ItemNotFound is the missing-item result")
    let missingWithPayload = try KeychainStore.decodeReadResult(status: errSecItemNotFound, result: bytes)
    require(missingWithPayload == nil, "A payload must not override ItemNotFound")

    expectReadError(.invalidResult, status: errSecSuccess, result: nil,
                    "Success without returned data")
    expectReadError(.invalidResult, status: errSecSuccess, result: text as NSString,
                    "Success with a non-Data result")
    expectReadError(.invalidUTF8, status: errSecSuccess, result: Data([0xC3, 0x28]) as NSData,
                    "Success with malformed UTF-8")

    let accessFailures: [(String, OSStatus)] = [
      ("InteractionNotAllowed", errSecInteractionNotAllowed),
      ("AuthFailed", errSecAuthFailed),
      ("NotAvailable", errSecNotAvailable),
      ("MissingEntitlement", errSecMissingEntitlement),
    ]
    for (name, status) in accessFailures {
      expectReadError(.status(status), status: status, result: nil,
                      "\(name) without a payload")
      expectReadError(.status(status), status: status, result: bytes,
                      "\(name) with a valid payload")
    }
    print("Keychain read checks passed: 15 decoding cases; no real Keychain access.")
  }
}
