import Foundation
import Security
import ComposeApp

final class KeychainVault: NSObject, IosConnectionVault {
    private struct Record: Codable {
        let server: String
        let token: String
    }
    private let service = "com.yeobaek.memo.workspace"
    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: service,
         kSecAttrAccount as String: "workspace"]
    }

    func load() throws -> IosConnectionSnapshot {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &result)
        if status == errSecItemNotFound { return IosConnectionSnapshot(connection: nil) }
        guard status == errSecSuccess, let data = result as? Data else {
            throw NSError(domain: "MemoKeychain", code: Int(status))
        }
        let record = try JSONDecoder().decode(Record.self, from: data)
        return IosConnectionSnapshot(connection: WorkspaceConnection(server: record.server, token: record.token))
    }

    func save(connection: WorkspaceConnection) throws {
        let data = try JSONEncoder().encode(Record(server: connection.server, token: connection.token))
        let attributes: [String: Any] = [
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        var status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var inserted = query
            attributes.forEach { inserted[$0.key] = $0.value }
            status = SecItemAdd(inserted as CFDictionary, nil)
        }
        guard status == errSecSuccess else {
            NSLog("MemoVault save-status=%d", status)
            throw NSError(domain: "MemoKeychain", code: Int(status))
        }
    }
}
