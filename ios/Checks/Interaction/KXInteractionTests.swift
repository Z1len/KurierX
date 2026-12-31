import XCTest

final class KXInteractionTests: XCTestCase {
  @MainActor
  private func launchVerification() -> XCUIApplication {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments = ["-kxVerifyScreen", "interaction", "-kxGuideSeen", "YES", "-kxSplash", "NO"]
    app.launch()
    XCTAssertTrue(app.staticTexts["interaction.counter"].waitForExistence(timeout: 45),
                  "The isolated interaction screen did not launch.")
    return app
  }

  @MainActor
  private func waitForHittable(_ element: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
    let condition = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "exists == true AND hittable == true"), object: element
    )
    XCTAssertEqual(XCTWaiter.wait(for: [condition], timeout: 15), .completed,
                   "Expected control is not available for a normal tap: \(element)", file: file, line: line)
  }

  @MainActor
  private func expectCount(_ number: Int, in app: XCUIApplication,
                           file: StaticString = #filePath, line: UInt = #line) {
    let condition = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "label == %@", "Нажатий: \(number)"),
      object: app.staticTexts["interaction.counter"]
    )
    XCTAssertEqual(XCTWaiter.wait(for: [condition], timeout: 10), .completed,
                   "One short tap must increment the counter exactly once to \(number).", file: file, line: line)
  }

  @MainActor
  private func expectValue(_ value: String, in field: XCUIElement,
                           file: StaticString = #filePath, line: UInt = #line) {
    let condition = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: field)
    XCTAssertEqual(XCTWaiter.wait(for: [condition], timeout: 10), .completed,
                   "A tap must retain text-field focus and typed text.", file: file, line: line)
  }

  @MainActor
  func testShortTapsReachButtonEdgesAndRetainKeyboardFocus() {
    let app = launchVerification()
    let icon = app.buttons["interaction.icon"]
    let primary = app.buttons["interaction.primary"]
    let field = app.textFields["interaction.text"]
    var count = 0

    waitForHittable(icon)
    XCTAssertGreaterThanOrEqual(icon.frame.width, 43.9)
    XCTAssertGreaterThanOrEqual(icon.frame.height, 43.9)
    XCTAssertLessThanOrEqual(icon.frame.width, 44.1)
    XCTAssertLessThanOrEqual(icon.frame.height, 44.1)

    // The four corner taps lie inside the 44 pt control but outside its visual
    // circle. This catches the previous reduced hit region, without a hold,
    // force press, synthetic action callback, or retrying a missed tap.
    icon.tap()
    count += 1; expectCount(count, in: app)
    for point in [CGVector(dx: 0.08, dy: 0.08), CGVector(dx: 0.92, dy: 0.08),
                  CGVector(dx: 0.08, dy: 0.92), CGVector(dx: 0.92, dy: 0.92)] {
      icon.coordinate(withNormalizedOffset: point).tap()
      count += 1; expectCount(count, in: app)
    }

    waitForHittable(primary)
    primary.tap()
    count += 1; expectCount(count, in: app)
    for point in [CGVector(dx: 0.02, dy: 0.50), CGVector(dx: 0.98, dy: 0.50)] {
      primary.coordinate(withNormalizedOffset: point).tap()
      count += 1; expectCount(count, in: app)
    }

    // The same parent ScrollView also contains the keyboard-dismiss modifier.
    // A native field tap must focus the field, and a single button tap while the
    // keyboard is visible must reach the button on its first attempt.
    waitForHittable(field)
    field.tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 15), "The software keyboard did not open.")
    field.typeText("12")
    expectValue("12", in: field)
    waitForHittable(primary)
    primary.tap()
    count += 1; expectCount(count, in: app)
    expectValue("12", in: field)

    field.tap()
    field.typeText("3")
    expectValue("123", in: field)
    expectCount(9, in: app)

    let evidence = XCTAttachment(screenshot: app.screenshot())
    evidence.name = "single-taps-and-keyboard"
    evidence.lifetime = .keepAlways
    add(evidence)
  }

  @MainActor
  func testProductionMoreSettingsAndBackUseSingleTaps() {
    let app = launchVerification()
    let more = app.buttons["interaction.more"]
    waitForHittable(more)
    more.tap()

    // The production header gear is visible immediately. Its stable identifier
    // excludes the separate Settings row far below in the lazy list.
    let settings = app.buttons["kx.more.settings"]
    waitForHittable(settings)
    settings.tap()
    XCTAssertTrue(app.navigationBars["Настройки"].waitForExistence(timeout: 15))
    XCTAssertTrue(app.textFields["Доплата Region, Kč"].waitForExistence(timeout: 15),
                  "The production Settings screen did not appear.")

    let back = app.buttons["Назад"].firstMatch
    waitForHittable(back)
    back.tap()
    waitForHittable(settings)
    XCTAssertTrue(app.staticTexts["Ещё"].firstMatch.waitForExistence(timeout: 15),
                  "Back must return to the production More screen.")
    let departed = XCTNSPredicateExpectation(
      predicate: NSPredicate(format: "exists == false"), object: app.navigationBars["Настройки"]
    )
    XCTAssertEqual(XCTWaiter.wait(for: [departed], timeout: 10), .completed)

    let evidence = XCTAttachment(screenshot: app.screenshot())
    evidence.name = "production-more-settings-back"
    evidence.lifetime = .keepAlways
    add(evidence)
  }
}
