import XCTest

final class LumiUITests: XCTestCase {
    override func setUp() { super.setUp(); continueAfterFailure = false }
    @MainActor private func openBackup(_ app: XCUIApplication) {
        let web = app.webViews.firstMatch
        let existing = web.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Автозагрузка с iPhone'")).firstMatch
        if existing.exists { existing.tap(); return }
        web.buttons["Добавить фото и видео"].tap()
        let backup = web.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Автозагрузка с iPhone'")).firstMatch
        XCTAssertTrue(backup.waitForExistence(timeout: 10))
        backup.tap()
    }
    @MainActor func testAppearanceAndProfileEntry() {
        let app = XCUIApplication(); app.launch()
        XCTAssertTrue(app.webViews.firstMatch.staticTexts["Все фотографии"].firstMatch.waitForExistence(timeout: 20))
        XCTAssertFalse(app.navigationBars["Lumi"].exists)
        XCTAssertFalse(app.buttons["Сервер Lumi"].exists)
        XCTAssertLessThanOrEqual(app.webViews.firstMatch.frame.minY, 1, "The gallery must extend behind the system status area")
        let gallery = XCTAttachment(screenshot: app.screenshot()); gallery.name = "Lumi-gallery-without-added-toolbar"; gallery.lifetime = .keepAlways; add(gallery)
        openBackup(app)
        XCTAssertTrue(app.navigationBars["Резервная копия"].waitForExistence(timeout: 10))
        let settings = XCTAttachment(screenshot: app.screenshot()); settings.name = "Lumi-backup-from-profile"; settings.lifetime = .keepAlways; add(settings)
    }
    @MainActor func testThumbnailPrefetchAndAddIntegration() {
        let app = XCUIApplication(); app.launch()
        XCTAssertTrue(app.webViews.firstMatch.staticTexts["Все фотографии"].firstMatch.waitForExistence(timeout: 20))
        app.webViews.firstMatch.buttons["Добавить фото и видео"].tap()
        XCTAssertTrue(app.webViews.firstMatch.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Автозагрузка с iPhone'")).firstMatch.waitForExistence(timeout: 10))
        let ready = app.webViews.firstMatch.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Миниатюры сохранены на iPhone'")).firstMatch
        XCTAssertTrue(ready.waitForExistence(timeout: 60), app.debugDescription)
        let saved = XCTAttachment(screenshot: app.screenshot()); saved.name = "Lumi-add-and-cached-thumbnails"; saved.lifetime = .keepAlways; add(saved)
    }
    @MainActor func testConnectLoginAndBackupSettings() throws {
        let app = XCUIApplication()
        app.launch()
        let field = app.textFields["serverAddress"]
        if field.waitForExistence(timeout: 3) {
        field.tap(); field.typeText("http://example.com")
        app.buttons["connectServer"].tap()
        XCTAssertTrue(app.staticTexts["Укажи HTTPS-адрес сервера без пути. HTTP разрешён только в локальной сети."].waitForExistence(timeout: 5))
        field.tap()
        field.press(forDuration: 1.2)
        if app.menuItems["Select All"].waitForExistence(timeout: 2) { app.menuItems["Select All"].tap() }
        // Clear without clipboard or assumptions about the device's keyboard language.
        let current = field.value as? String ?? ""
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
        field.typeText("http://127.0.0.1:18798")
        app.buttons["connectServer"].tap()
        }
        let web = app.webViews.firstMatch
        XCTAssertTrue(web.waitForExistence(timeout: 20))
        let login = web.textFields.firstMatch
        if login.waitForExistence(timeout: 5) {
            login.tap(); login.typeText("iosqa")
            let password = web.secureTextFields.firstMatch
            password.tap(); password.typeText("123456789012345")
            web.buttons["Войти"].tap()
        }
        XCTAssertTrue(web.staticTexts["Все фотографии"].firstMatch.waitForExistence(timeout: 20), app.debugDescription)
        let gallery = XCTAttachment(screenshot: app.screenshot()); gallery.name = "Lumi-existing-gallery"; gallery.lifetime = .keepAlways; add(gallery)
        openBackup(app)
        XCTAssertTrue(app.navigationBars["Резервная копия"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["iOS QA"].exists, app.debugDescription)
        let enabled = app.switches["Сохранять на сервер"]
        XCTAssertTrue(enabled.isEnabled)
        if enabled.value as? String != "1" { enabled.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap() }
        XCTAssertEqual(enabled.value as? String, "1", "Backup toggle must be on before saving")
        app.descendants(matching: .any)["backupInterval"].firstMatch.tap()
        app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Раз в неделю'")).firstMatch.tap()
        XCTAssertEqual(enabled.value as? String, "1", "Changing interval must preserve the backup toggle")
        let settings = XCTAttachment(screenshot: app.screenshot()); settings.name = "Lumi-native-backup-settings"; settings.lifetime = .keepAlways; add(settings)
        app.buttons["Готово"].tap()
        // On the isolated QA simulator Photos access is pre-granted with simctl.
        XCTAssertTrue(app.webViews.firstMatch.waitForExistence(timeout: 10))
        openBackup(app)
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Раз в неделю' OR value == 'Раз в неделю'")).firstMatch.waitForExistence(timeout: 10))
        app.swipeUp()
        app.swipeUp()
        let upload = app.buttons["Загрузить сейчас"]
        XCTAssertTrue(upload.waitForExistence(timeout: 5))
        upload.tap()
        // Give URLSession time to deliver the seeded original to the real Lumi API.
        let saved = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH 'Загружено:' OR label BEGINSWITH 'Очередь проверена.'")).firstMatch
        XCTAssertTrue(saved.waitForExistence(timeout: 45), app.debugDescription)
    }
}
