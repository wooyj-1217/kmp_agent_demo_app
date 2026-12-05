import XCTest
import UIKit

/// Run on a fresh simulator owned by the verification driver. No repository injection.
final class MemoSmokeTests: XCTestCase {
    private func writeOwnedClipboard(_ text: String) -> Bool {
        let write = { () -> Bool in
            let data = Data(text.utf8)
            UIPasteboard.general.setData(data, forPasteboardType: "public.utf8-plain-text")
            return UIPasteboard.general.data(forPasteboardType: "public.utf8-plain-text") == data
        }
        return Thread.isMainThread ? write() : DispatchQueue.main.sync(execute: write)
    }
    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func field(_ app: XCUIApplication, _ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(identifier: label).firstMatch
    }

    private func controlText(_ element: XCUIElement) -> String {
        let nodes = [element] + element.descendants(matching: .any).allElementsBoundByIndex
        if let value = nodes.compactMap({ $0.value as? String }).first(where: { !$0.isEmpty }) {
            return value
        }
        return nodes.filter { $0.elementType == .staticText }.map(\.label).joined(separator: "\n")
    }

    private func assertBody(_ element: XCUIElement, contains body: String) {
        let expected = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            self.controlText(element) == body
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [expected], timeout: 10), .completed,
                       "Body accessibility text: \(controlText(element).debugDescription); \(element.debugDescription)")
    }

    func testUnicodePersistenceAndDelete() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.buttons["새 메모"].waitForExistence(timeout: 20))
        app.buttons["새 메모"].tap()
        let title = "iOS 메모 " + UUID().uuidString + " 한글 📝"
        let body = "첫째 줄 한글\n두 번째 줄 café 日本語 📝"
        let titleField = field(app, "메모 제목")
        XCTAssertTrue(titleField.waitForExistence(timeout: 10))
        titleField.tap()
        titleField.typeText(title)
        let bodyField = field(app, "메모 본문")
        XCTAssertTrue(bodyField.waitForExistence(timeout: 10))
        bodyField.tap()
        bodyField.typeText(body)
        capture("01-unicode-entered")
        assertBody(bodyField, contains: body)
        var savedSince: Date?
        let stableSaved = NSPredicate { _, _ in
            guard app.staticTexts["기기에 저장됨"].exists else { savedSince = nil; return false }
            if savedSince == nil { savedSince = Date() }
            return Date().timeIntervalSince(savedSince!) >= 0.8
        }
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: stableSaved, object: nil)], timeout: 15), .completed)
        capture("01-unicode-saved")
        app.terminate()
        app.launch()
        let row = app.staticTexts[title].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 20))
        row.tap()
        let reopenedBody = field(app, "메모 본문")
        XCTAssertTrue(reopenedBody.waitForExistence(timeout: 10))
        capture("02-restarted-content")
        assertBody(reopenedBody, contains: body)
        app.buttons["선택한 메모 삭제"].tap()
        XCTAssertTrue(app.staticTexts["메모를 삭제할까요?"].waitForExistence(timeout: 10))
        capture("03-delete-dialog")
        app.buttons["취소"].tap()
        assertBody(field(app, "메모 본문"), contains: body)
        app.buttons["선택한 메모 삭제"].tap()
        XCTAssertTrue(app.staticTexts["메모를 삭제할까요?"].waitForExistence(timeout: 10))
        let confirmation = app.buttons["메모 삭제 확인"]
        XCTAssertTrue(confirmation.waitForExistence(timeout: 10))
        confirmation.tap()
        XCTAssertTrue(app.staticTexts["생각을 적을 빈 공간입니다"].waitForExistence(timeout: 15))
        capture("04-deleted-list")
    }

    private struct ServerFixture: Decodable {
        let server: String
        let token: String
        let control: String
        let restartMarker: String
        let recoveryMarker: String
    }

    private func marker(_ fixture: ServerFixture, _ name: String) -> URL {
        URL(fileURLWithPath: fixture.control).appendingPathComponent(name)
    }

    private func signal(_ fixture: ServerFixture, _ name: String) throws {
        try Data().write(to: marker(fixture, name), options: .atomic)
    }

    private func recordInput(_ fixture: ServerFixture, _ name: String, body: String) throws {
        let path = marker(fixture, name)
        try JSONSerialization.data(withJSONObject: ["body": body]).write(to: path, options: .atomic)
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: path.path)
    }

    private func awaitHost(_ fixture: ServerFixture, _ name: String) throws {
        let expected = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            FileManager.default.fileExists(atPath: self.marker(fixture, name).path) ||
                FileManager.default.fileExists(atPath: self.marker(fixture, "failed").path)
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [expected], timeout: 90), .completed, "Owned host fixture phase timed out")
        XCTAssertFalse(FileManager.default.fileExists(atPath: marker(fixture, "failed").path), "Owned host fixture verification failed")
    }

    private func insertBody(_ element: XCUIElement, old: String, insertion: String) -> String {
        assertBody(element, contains: old)
        XCTAssertFalse(old.contains(insertion))
        element.tap()
        Thread.sleep(forTimeInterval: 0.4)
        let app = XCUIApplication()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "Tapping the editor area must focus its input")
        element.typeText(insertion)
        let inserted = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in
            let value = self.controlText(element)
            return value.components(separatedBy: insertion).count == 2 &&
                value.replacingOccurrences(of: insertion, with: "") == old
        }, object: nil)
        XCTAssertEqual(XCTWaiter.wait(for: [inserted], timeout: 10), .completed,
                       "A real UI insertion must preserve every original character")
        return controlText(element)
    }

    func testServerVaultAndStorageRecovery() throws {
        continueAfterFailure = false
        guard let path = ProcessInfo.processInfo.environment["MEMO_QA_FIXTURE"] else {
            throw XCTSkip("Requires a private owned backend fixture from the integration driver")
        }
        let fixtureURL = URL(fileURLWithPath: path)
        let fixture: ServerFixture
        do { fixture = try JSONDecoder().decode(ServerFixture.self, from: Data(contentsOf: fixtureURL)) }
        catch { XCTFail("Could not read owned fixture"); return }
        try FileManager.default.removeItem(at: fixtureURL)
        let title = "iOS 실제 서버·Keychain 검증"
        let body = "iOS 실제 서버 첫 업로드 👋"
        let remote = "다른 클라이언트에서 내려온 본문 👋"
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.staticTexts["기기의 메모를 읽지 못했습니다. 저장소를 지우지 말고 다시 시도해 주세요."].waitForExistence(timeout: 20))
        capture("05-native-migration-failed-preserved")
        app.terminate()
        try signal(fixture, "migration-failed")
        try awaitHost(fixture, "migration-repaired")
        app.launch()
        XCTAssertTrue(app.staticTexts["로컬 초안"].firstMatch.waitForExistence(timeout: 20))
        app.staticTexts["로컬 초안"].firstMatch.tap()
        assertBody(field(app, "메모 본문"), contains: "dirty 본문 👋")
        capture("05-native-dirty-upgrade-reopened")
        try signal(fixture, "migration-open")
        try awaitHost(fixture, "migration-verified")
        app.terminate()
        try signal(fixture, "migration-cleanup")
        try awaitHost(fixture, "migration-cleaned")
        app.launch()
        XCTAssertTrue(app.buttons["작업공간 연결"].waitForExistence(timeout: 20))
        app.buttons["작업공간 연결"].tap()
        let server = field(app, "서버 주소")
        server.tap()
        // Default value is localhost:8080; replace through the text-editing UI.
        server.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        server.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: "http://localhost:8080".count))
        server.typeText(fixture.server)
        XCTAssertTrue(field(app, "작업공간 토큰").exists)
        addTeardownBlock { _ = self.writeOwnedClipboard("") }
        addUIInterruptionMonitor(withDescription: "Owned simulator clipboard permission") { alert in
            for label in ["Allow Paste", "붙여넣기 허용"] where alert.buttons[label].exists {
                alert.buttons[label].tap(); return true
            }
            return false
        }
        let clipboardWritten = writeOwnedClipboard(fixture.token)
        XCTAssertTrue(clipboardWritten, "Owned runner could not prepare clipboard")
        try signal(fixture, "clipboard-requested")
        try awaitHost(fixture, "clipboard-ready")
        app.buttons["토큰 붙여넣기"].tap()
        let allowPaste = app.buttons.matching(NSPredicate(format: "label IN %@", ["Allow Paste", "붙여넣기 허용"])).firstMatch
        if allowPaste.waitForExistence(timeout: 1) { allowPaste.tap() }
        if app.staticTexts["클립보드에 텍스트가 없습니다."].waitForExistence(timeout: 1) {
            app.buttons["토큰 붙여넣기"].tap()
        }
        if app.staticTexts["붙여넣지 못했습니다. 토큰을 직접 입력해 주세요."].waitForExistence(timeout: 3) {
            // Simulator system paste permission can be denied (recorded PBErrorDomain 13).
            // Validate the real manual input route; never inject a connection or token into app storage.
            field(app, "작업공간 토큰").tap()
            field(app, "작업공간 토큰").typeText(fixture.token)
            try signal(fixture, "manual-token-entry")
        }
        app.buttons["연결"].tap()
        let closed = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in !app.staticTexts["비공개 작업공간 연결"].exists }, object: nil)
        let connectionResult = XCTWaiter.wait(for: [closed], timeout: 20)
        if connectionResult != .completed {
            capture("06-native-connection-failed")
            let hierarchy = XCTAttachment(string: app.debugDescription)
            hierarchy.name = "06-native-connection-failed-hierarchy"
            hierarchy.lifetime = .keepAlways
            add(hierarchy)
        }
        XCTAssertEqual(connectionResult, .completed)
        _ = writeOwnedClipboard("")
        app.buttons["새 메모"].tap()
        field(app, "메모 제목").tap(); field(app, "메모 제목").typeText(title)
        field(app, "메모 본문").tap(); field(app, "메모 본문").typeText(body)
        try signal(fixture, "connected")
        try awaitHost(fixture, "remote-ready")
        capture("05-real-server-upload")
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts[title].firstMatch.waitForExistence(timeout: 20))
        app.staticTexts[title].firstMatch.tap()
        assertBody(field(app, "메모 본문"), contains: remote)
        let restarted = insertBody(field(app, "메모 본문"), old: remote, insertion: fixture.restartMarker)
        try recordInput(fixture, "restart-input.json", body: restarted)
        try signal(fixture, "restart-edited")
        try awaitHost(fixture, "fault-ready")
        capture("06-keychain-reloaded-upload")
        let recovered = insertBody(field(app, "메모 본문"), old: restarted, insertion: fixture.recoveryMarker)
        try recordInput(fixture, "recovery-input.json", body: recovered)
        XCTAssertTrue(app.staticTexts["저장하지 못함"].waitForExistence(timeout: 20))
        assertBody(field(app, "메모 본문"), contains: recovered)
        app.buttons["텍스트 복사"].tap()
        XCTAssertTrue(app.staticTexts["텍스트를 복사했습니다"].waitForExistence(timeout: 10))
        capture("07-storage-copy-confirmed")
        try signal(fixture, "copy-requested")
        try awaitHost(fixture, "copy-verified")
        app.buttons["목록으로"].tap()
        XCTAssertTrue(app.buttons["계속 편집"].waitForExistence(timeout: 10))
        app.buttons["계속 편집"].tap()
        assertBody(field(app, "메모 본문"), contains: recovered)
        Thread.sleep(forTimeInterval: 0.8)
        XCTAssertTrue(app.staticTexts["저장하지 못함"].exists)
        capture("07-storage-failure-copy-leave-cancel")
        try signal(fixture, "fault-observed")
        try awaitHost(fixture, "fault-cleared")
        app.buttons["저장 재시도"].tap()
        try signal(fixture, "retry-saved")
        try awaitHost(fixture, "retry-verified")
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts[title].firstMatch.waitForExistence(timeout: 20))
        app.staticTexts[title].firstMatch.tap()
        assertBody(field(app, "메모 본문"), contains: recovered)
        capture("08-recovered-after-restart")
        app.buttons["선택한 메모 삭제"].tap()
        XCTAssertTrue(app.buttons["메모 삭제 확인"].waitForExistence(timeout: 10))
        app.buttons["메모 삭제 확인"].tap()
        try signal(fixture, "deleted")
        try awaitHost(fixture, "delete-verified")
    }
}
