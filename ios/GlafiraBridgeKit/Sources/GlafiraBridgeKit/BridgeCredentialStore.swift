import Foundation
import CoreFoundation
import Security
import LocalAuthentication
import Darwin

/// Non-secret lifecycle identity of the authoritative Windows Hub enrollment.
/// Validated in-memory Hub binding. Deprecated Codable remains available for source-compatible
/// non-persistence interchange. Persisted values MUST use BridgeHubBindingPersistence,
/// which validates the original bytes before JSON materialization.
public struct BridgeHubBinding: Equatable, Sendable {
    public let desktopHubId: String
    /// Canonical HTTPS endpoint including the Windows Hub API base path.
    public let endpoint: String
    public let certificateSHA256: String
    public let scopes: [String]
    public let enrolledAtEpochMs: Int64
    public let expiresAtEpochMs: Int64

    /// Origin accepted by PinnedBridgeHTTPSClient; endpoint retains /bridge/v1.
    public var transportOrigin: String {
        var components = URLComponents(string: endpoint)!
        components.path = ""
        return components.string!
    }

    public init(
        desktopHubId: String,
        endpoint: String,
        certificateSHA256: String,
        scopes: [String],
        enrolledAtEpochMs: Int64,
        expiresAtEpochMs: Int64
    ) throws {
        guard BridgeHubBindingValidation.validIdentifier(desktopHubId),
              let canonicalEndpoint = BridgeHubBindingValidation.canonicalEndpoint(endpoint),
              BridgeHubBindingValidation.validPin(certificateSHA256),
              !scopes.isEmpty,
              scopes.count <= 32,
              scopes.count == Set(scopes).count,
              scopes.allSatisfy(BridgeHubBindingValidation.validScope),
              (1...BridgeHubBindingValidation.maximumUnixEpochMilliseconds).contains(enrolledAtEpochMs),
              (1...BridgeHubBindingValidation.maximumUnixEpochMilliseconds).contains(expiresAtEpochMs),
              expiresAtEpochMs > enrolledAtEpochMs else {
            throw BridgeHubBindingError.invalidBinding
        }
        let lifetime = expiresAtEpochMs - enrolledAtEpochMs
        guard (BridgeHubBindingValidation.minimumLifetimeMilliseconds...BridgeHubBindingValidation.maximumLifetimeMilliseconds).contains(lifetime) else {
            throw BridgeHubBindingError.invalidBinding
        }
        self.desktopHubId = desktopHubId
        self.endpoint = canonicalEndpoint
        self.certificateSHA256 = certificateSHA256
        self.scopes = scopes.sorted()
        self.enrolledAtEpochMs = enrolledAtEpochMs
        self.expiresAtEpochMs = expiresAtEpochMs
    }

    public func validate() throws {
        let canonical = try BridgeHubBinding(
            desktopHubId: desktopHubId,
            endpoint: endpoint,
            certificateSHA256: certificateSHA256,
            scopes: scopes,
            enrolledAtEpochMs: enrolledAtEpochMs,
            expiresAtEpochMs: expiresAtEpochMs
        )
        guard canonical == self else { throw BridgeHubBindingError.invalidBinding }
    }
}

 
/// Compatibility Codable conformance for clients that previously used the public model
/// with generic encoders/decoders. This path validates the resulting model but cannot
/// inspect original JSON bytes for duplicate keys or pre-parse resource limits; persisted
/// Hub bindings must therefore continue to use BridgeHubBindingPersistence.decode(_:) instead.
@available(*, deprecated, message: "Use BridgeHubBindingPersistence for persisted Hub bindings.")
extension BridgeHubBinding: Codable {
    private enum CodingKeys: String, CodingKey {
        case desktopHubId
        case endpoint
        case certificateSHA256
        case scopes
        case enrolledAtEpochMs
        case expiresAtEpochMs
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        // Preserve precise type/missing-key errors emitted by the decoder. This is the
        // legacy Codable interchange path, so normalize only unreserved endpoint escapes.
        let desktopHubId = try container.decode(String.self, forKey: .desktopHubId)
        let storedEndpoint = try container.decode(String.self, forKey: .endpoint)
        let certificateSHA256 = try container.decode(String.self, forKey: .certificateSHA256)
        let scopes = try container.decode([String].self, forKey: .scopes)
        let enrolledAtEpochMs = try container.decode(Int64.self, forKey: .enrolledAtEpochMs)
        let expiresAtEpochMs = try container.decode(Int64.self, forKey: .expiresAtEpochMs)
        let endpoint = BridgeHubBindingValidation.canonicalizeLegacyEndpoint(storedEndpoint) ?? storedEndpoint
        do {
            try self.init(
                desktopHubId: desktopHubId,
                endpoint: endpoint,
                certificateSHA256: certificateSHA256,
                scopes: scopes,
                enrolledAtEpochMs: enrolledAtEpochMs,
                expiresAtEpochMs: expiresAtEpochMs
            )
        } catch {
            throw DecodingError.dataCorrupted(
                .init(codingPath: decoder.codingPath, debugDescription: "Invalid Windows Hub binding.", underlyingError: error)
            )
        }
    }

    public func encode(to encoder: Encoder) throws {
        try validate()
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(desktopHubId, forKey: .desktopHubId)
        try container.encode(endpoint, forKey: .endpoint)
        try container.encode(certificateSHA256, forKey: .certificateSHA256)
        try container.encode(scopes, forKey: .scopes)
        try container.encode(enrolledAtEpochMs, forKey: .enrolledAtEpochMs)
        try container.encode(expiresAtEpochMs, forKey: .expiresAtEpochMs)
    }
}

private enum BridgeHubBindingValidation {
    static let maximumUnixEpochMilliseconds: Int64 = 253_402_300_799_999
    static let minimumLifetimeMilliseconds: Int64 = 60 * 60 * 1_000
    static let maximumLifetimeMilliseconds: Int64 = 365 * 24 * 60 * 60 * 1_000

    private static let supportedScopes: Set<String> = [
        "approval.request",
        "conversation.append",
        "conversation.read",
        "desktop.task.claim",
        "desktop.task.result",
        "ownership.read",
        "project.read"
    ]

    static func validIdentifier(_ value: String) -> Bool {
        (8...128).contains(value.utf8.count) && value.allSatisfy {
            $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" || $0 == ".")
        }
    }

    static func canonicalEndpoint(_ value: String) -> String? {
        guard value.utf8.count <= 512, var components = URLComponents(string: value),
              components.scheme?.lowercased() == "https",
              let rawHost = components.host else {
            return nil
        }
        let host = rawHost.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        let canonicalHost: String
        if host.contains(":") {
            guard let ipv6 = canonicalUniqueLocalIPv6Address(host) else { return nil }
            canonicalHost = "[\(ipv6)]"
        } else {
            guard isPrivateIPv4Address(host) else { return nil }
            canonicalHost = host.lowercased()
        }
        let effectivePort = components.port ?? 8443
        guard components.user == nil,
              components.password == nil,
              components.query == nil,
              components.fragment == nil,
              components.percentEncodedPath == "/bridge/v1",
              (1024...65_535).contains(effectivePort) else {
            return nil
        }
        components.scheme = "https"
        components.host = canonicalHost
        components.port = effectivePort
        guard let normalized = components.string,
              let normalizedComponents = URLComponents(string: normalized),
              normalizedComponents.percentEncodedPath == "/bridge/v1",
              let normalizedURL = URL(string: normalized),
              normalizedURL.scheme == "https",
              normalizedURL.port == effectivePort else {
            return nil
        }
        return normalizedURL.absoluteString
    }

    /// Migrates the former Codable root-object endpoint spelling. Only RFC 3986
    /// unreserved bytes are decoded; reserved escapes remain escaped and fail the
    /// strict canonical endpoint check rather than changing path semantics.
    static func canonicalizeLegacyEndpoint(_ value: String) -> String? {
        // Enforce the byte bound before URLComponents parses or allocates the endpoint.
        guard value.utf8.count <= 512,
              var components = URLComponents(string: value) else { return nil }
        let bytes = Array(components.percentEncodedPath.utf8)
        let hex = Array("0123456789ABCDEF".utf8)
        var normalized: [UInt8] = []
        var index = 0

        func hexValue(_ byte: UInt8) -> UInt8? {
            switch byte {
            case 0x30...0x39: return byte - 0x30
            case 0x41...0x46: return byte - 0x41 + 10
            case 0x61...0x66: return byte - 0x61 + 10
            default: return nil
            }
        }

        while index < bytes.count {
            if bytes[index] == 0x25, index + 2 < bytes.count,
               let high = hexValue(bytes[index + 1]),
               let low = hexValue(bytes[index + 2]) {
                let decoded = (high << 4) | low
                let unreserved = (0x41...0x5A).contains(decoded) ||
                    (0x61...0x7A).contains(decoded) ||
                    (0x30...0x39).contains(decoded) ||
                    [0x2D, 0x2E, 0x5F, 0x7E].contains(decoded)
                if unreserved {
                    normalized.append(decoded)
                } else {
                    normalized.append(0x25)
                    normalized.append(hex[Int(high)])
                    normalized.append(hex[Int(low)])
                }
                index += 3
            } else {
                normalized.append(bytes[index])
                index += 1
            }
        }

        guard let path = String(bytes: normalized, encoding: .utf8) else { return nil }
        components.percentEncodedPath = path
        return components.string
    }

    private static func isPrivateIPv4Address(_ host: String) -> Bool {
        var ipv4 = in_addr()
        guard host.withCString({ inet_pton(AF_INET, $0, &ipv4) }) == 1 else { return false }
        let octets = host.split(separator: ".").compactMap { UInt8($0) }
        guard octets.count == 4 else { return false }
        return octets[0] == 10 ||
            (octets[0] == 172 && (16...31).contains(octets[1])) ||
            (octets[0] == 192 && octets[1] == 168)
    }

    private static func canonicalUniqueLocalIPv6Address(_ host: String) -> String? {
        var ipv6 = in6_addr()
        guard host.withCString({ inet_pton(AF_INET6, $0, &ipv6) }) == 1 else { return nil }
        let bytes = withUnsafeBytes(of: ipv6) { Array($0.prefix(16)) }
        guard bytes.count == 16, (bytes[0] & 0xFE) == 0xFC else { return nil }
        var buffer = [CChar](repeating: 0, count: Int(INET6_ADDRSTRLEN))
        let rendered = withUnsafePointer(to: &ipv6) { address in
            buffer.withUnsafeMutableBufferPointer { output in
                inet_ntop(AF_INET6, address, output.baseAddress, socklen_t(output.count))
            }
        }
        guard rendered != nil else { return nil }
        return String(cString: buffer)
    }

    static func validPin(_ value: String) -> Bool {
        value.utf8.count == 64 && value.allSatisfy {
            $0.isASCII && $0.isHexDigit && !$0.isUppercase
        }
    }

    static func validScope(_ value: String) -> Bool {
        supportedScopes.contains(value)
    }
}

public enum BridgeHubBindingError: Error, Equatable, Sendable {
    case invalidBinding
}

public enum BridgeHubBindingPersistenceError: Error, Equatable, Sendable {
    case invalidPayload
    case payloadTooLarge
    case payloadTooDeep
    case duplicateJSONKey
}

/// Versioned migration replacement for the former Codable model API.
/// This codec handles one standalone binding payload, not an enclosing record.
/// For an enclosing record with the canonical field names, preserve the exact raw JSON
/// byte range of its binding value and pass only that value to decode(_:). Records that
/// rename binding fields must use decode(_:keyMapping:) so duplicate-key validation still
/// runs on the original bytes before the keys are normalized.
/// Versioned root-object output remains readable by older Codable clients, which ignore
/// the additive schemaVersion key. The strict byte decoder remains the persistence boundary.
public enum BridgeHubBindingPersistence {
    public static let currentSchemaVersion = 1
    static let maximumPayloadBytes = 4_096
    static let maximumJSONNestingDepth = 16

    public static func encode(_ binding: BridgeHubBinding) throws -> Data {
        do {
            try binding.validate()
            let bindingObject: [String: Any] = [
                "desktopHubId": binding.desktopHubId,
                "endpoint": binding.endpoint,
                "certificateSHA256": binding.certificateSHA256,
                "scopes": binding.scopes,
                "enrolledAtEpochMs": binding.enrolledAtEpochMs,
                "expiresAtEpochMs": binding.expiresAtEpochMs
            ]
            var versionedRoot = bindingObject
            versionedRoot["schemaVersion"] = currentSchemaVersion
            let data = try JSONSerialization.data(withJSONObject: versionedRoot, options: [.sortedKeys, .withoutEscapingSlashes])
            try validatePayloadSize(data)
            return data
        } catch let error as BridgeHubBindingError {
            throw error
        } catch let error as BridgeHubBindingPersistenceError {
            throw error
        } catch {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
    }

    private static func ownedSnapshot(_ input: Data) -> Data {
        input.withUnsafeBytes { buffer in
            buffer.isEmpty ? Data() : Data(bytes: buffer.baseAddress!, count: buffer.count)
        }
    }

    public static func decode(_ data: Data) throws -> BridgeHubBinding {
        try decode(data, makeSnapshot: ownedSnapshot)
    }

    // Test seam that retains the production byte-copy boundary while observing parser input.
    static func decode(_ data: Data, parseJSON: (Data) throws -> Any) throws -> BridgeHubBinding {
        try decode(data, makeSnapshot: ownedSnapshot, parseJSON: parseJSON)
    }

    /// Decode a legacy enclosing record whose binding fields used different JSON names.
    /// Duplicate-key and resource-limit validation runs against the original bytes before
    /// JSONSerialization materializes or the field names are normalized.
    public static func decode(
        _ data: Data,
        keyMapping: [String: String]
    ) throws -> BridgeHubBinding {
        let canonicalKeys: Set<String> = [
            "desktopHubId", "endpoint", "certificateSHA256", "scopes",
            "enrolledAtEpochMs", "expiresAtEpochMs"
        ]
        guard keyMapping.count == canonicalKeys.count,
              Set(keyMapping.values) == canonicalKeys else {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
        do {
            try validatePayloadSize(data)
            let ownedData = data.withUnsafeBytes { buffer in
                buffer.isEmpty ? Data() : Data(bytes: buffer.baseAddress!, count: buffer.count)
            }
            try validatePayloadSize(ownedData)
            try validateJSONStructure(ownedData)
            guard var root = try JSONSerialization.jsonObject(with: ownedData) as? [String: Any] else {
                throw BridgeHubBindingPersistenceError.invalidPayload
            }
            func remapFields(_ source: [String: Any]) throws -> [String: Any] {
                let schemaVersion = source["schemaVersion"]
                var fields = source
                fields.removeValue(forKey: "schemaVersion")
                guard Set(fields.keys) == Set(keyMapping.keys) else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                var mapped: [String: Any] = [:]
                for (oldName, canonicalName) in keyMapping {
                    guard let value = fields[oldName] else {
                        throw BridgeHubBindingPersistenceError.invalidPayload
                    }
                    mapped[canonicalName] = value
                }
                if let schemaVersion { mapped["schemaVersion"] = schemaVersion }
                return mapped
            }
            if Set(root.keys) == Set(["schemaVersion", "binding"]) {
                guard let nested = root["binding"] as? [String: Any] else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                root["binding"] = try remapFields(nested)
            } else {
                root = try remapFields(root)
            }
            let normalized = try JSONSerialization.data(
                withJSONObject: root,
                options: [.sortedKeys, .withoutEscapingSlashes]
            )
            return try decode(normalized)
        } catch let error as BridgeHubBindingError {
            throw error
        } catch let error as BridgeHubBindingPersistenceError {
            throw error
        } catch {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
    }

    // Internal seams prove size/depth guards run before snapshot creation and JSON materialization.
    static func decode(_ data: Data, makeSnapshot: (Data) -> Data) throws -> BridgeHubBinding {
        try decode(data, makeSnapshot: makeSnapshot, parseJSON: { try JSONSerialization.jsonObject(with: $0) })
    }

    static func decode(
        _ data: Data,
        makeSnapshot: (Data) -> Data,
        parseJSON: (Data) throws -> Any
    ) throws -> BridgeHubBinding {
        do {
            try validatePayloadSize(data)
            let ownedData = makeSnapshot(data)
            try validatePayloadSize(ownedData)
            try validateJSONStructure(ownedData)
            guard let root = try parseJSON(ownedData) as? [String: Any] else {
                throw BridgeHubBindingPersistenceError.invalidPayload
            }
            let bindingKeys: Set<String> = [
                "desktopHubId", "endpoint", "certificateSHA256", "scopes",
                "enrolledAtEpochMs", "expiresAtEpochMs"
            ]
            let object: [String: Any]
            let isLegacyRootObject: Bool
            if Set(root.keys) == Set(["schemaVersion", "binding"]) {
                guard integerValue(root["schemaVersion"]) == Int64(currentSchemaVersion),
                      let versionedBinding = root["binding"] as? [String: Any],
                      Set(versionedBinding.keys) == bindingKeys else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                object = versionedBinding
                isLegacyRootObject = false
            } else if Set(root.keys) == bindingKeys.union(["schemaVersion"]) {
                guard integerValue(root["schemaVersion"]) == Int64(currentSchemaVersion) else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                object = root
                isLegacyRootObject = false
            } else if Set(root.keys) == bindingKeys {
                // Read the former Codable root-object format for upgrade compatibility.
                // Normalize only percent-encoded unreserved path bytes during this migration.
                object = root
                isLegacyRootObject = true
            } else {
                throw BridgeHubBindingPersistenceError.invalidPayload
            }
            guard let desktopHubId = object["desktopHubId"] as? String,
                  let storedEndpoint = object["endpoint"] as? String,
                  let certificateSHA256 = object["certificateSHA256"] as? String,
                  let scopes = object["scopes"] as? [String],
                  let enrolledAtEpochMs = integerValue(object["enrolledAtEpochMs"]),
                  let expiresAtEpochMs = integerValue(object["expiresAtEpochMs"]) else {
                throw BridgeHubBindingPersistenceError.invalidPayload
            }
            let endpoint = isLegacyRootObject
                ? (BridgeHubBindingValidation.canonicalizeLegacyEndpoint(storedEndpoint) ?? storedEndpoint)
                : storedEndpoint
            return try BridgeHubBinding(
                desktopHubId: desktopHubId,
                endpoint: endpoint,
                certificateSHA256: certificateSHA256,
                scopes: scopes,
                enrolledAtEpochMs: enrolledAtEpochMs,
                expiresAtEpochMs: expiresAtEpochMs
            )
        } catch let error as BridgeHubBindingError {
            throw error
        } catch let error as BridgeHubBindingPersistenceError {
            throw error
        } catch {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
    }

    static func validatePayloadSize(_ data: Data) throws {
        guard data.count <= maximumPayloadBytes else {
            throw BridgeHubBindingPersistenceError.payloadTooLarge
        }
    }

    static func validateJSONStructure(_ data: Data) throws {
        var validator = StrictJSONStructureValidator(
            bytes: Array(data),
            maximumDepth: maximumJSONNestingDepth
        )
        try validator.validate()
    }

    private static func integerValue(_ value: Any?) -> Int64? {
        guard let number = value as? NSNumber,
              CFGetTypeID(number) != CFBooleanGetTypeID() else {
            return nil
        }
        return Int64(number.stringValue)
    }
}

/// Small pre-parse JSON scanner: detects duplicate decoded member names and bounds nesting
/// before JSONSerialization can collapse duplicate keys or allocate a deep object graph.
private struct StrictJSONStructureValidator {
    private let bytes: [UInt8]
    private let maximumDepth: Int
    private var index = 0
    private var duplicateKeyFound = false
    private var unsupportedNumberFound = false
    private let stringDecoder = JSONDecoder()

    init(bytes: [UInt8], maximumDepth: Int) {
        self.bytes = bytes
        self.maximumDepth = maximumDepth
    }

    mutating func validate() throws {
        skipWhitespace()
        try parseValue(depth: 0)
        skipWhitespace()
        guard index == bytes.count else { throw BridgeHubBindingPersistenceError.invalidPayload }
        if duplicateKeyFound { throw BridgeHubBindingPersistenceError.duplicateJSONKey }
        if unsupportedNumberFound { throw BridgeHubBindingPersistenceError.invalidPayload }
    }

    private mutating func parseValue(depth: Int) throws {
        skipWhitespace()
        guard index < bytes.count else { throw BridgeHubBindingPersistenceError.invalidPayload }
        switch bytes[index] {
        case 0x7B: try parseObject(depth: depth + 1) // {
        case 0x5B: try parseArray(depth: depth + 1) // [
        case 0x22: _ = try parseString(decodeValue: false)
        default: try parsePrimitive()
        }
    }

    private mutating func parseObject(depth: Int) throws {
        guard depth <= maximumDepth else { throw BridgeHubBindingPersistenceError.payloadTooDeep }
        index += 1
        skipWhitespace()
        if consume(0x7D) { return }
        var keys = Set<Data>()
        while true {
            skipWhitespace()
            let key = try parseString(decodeValue: true)
            guard let key else { throw BridgeHubBindingPersistenceError.invalidPayload }
            if !keys.insert(Data(key.utf8)).inserted { duplicateKeyFound = true }
            skipWhitespace()
            guard consume(0x3A) else { throw BridgeHubBindingPersistenceError.invalidPayload } // :
            try parseValue(depth: depth)
            skipWhitespace()
            if consume(0x2C) { continue } // ,
            if consume(0x7D) { return } // }
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
    }

    private mutating func parseArray(depth: Int) throws {
        guard depth <= maximumDepth else { throw BridgeHubBindingPersistenceError.payloadTooDeep }
        index += 1
        skipWhitespace()
        if consume(0x5D) { return }
        while true {
            try parseValue(depth: depth)
            skipWhitespace()
            if consume(0x2C) { continue } // ,
            if consume(0x5D) { return } // ]
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
    }

    private mutating func parseString(decodeValue: Bool) throws -> String? {
        guard consume(0x22) else { throw BridgeHubBindingPersistenceError.invalidPayload }
        let start = index - 1
        while index < bytes.count {
            let byte = bytes[index]
            if byte == 0x22 {
                index += 1
                let encoded = Data(bytes[start..<index])
                guard String(data: encoded, encoding: .utf8) != nil else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                guard decodeValue else { return nil }
                let keyBytes = Data(bytes[(start + 1)..<(index - 1)])
                if keyBytes.contains(0x5C) {
                    guard let value = try? stringDecoder.decode(String.self, from: encoded) else {
                        throw BridgeHubBindingPersistenceError.invalidPayload
                    }
                    return value
                }
                guard let value = String(data: keyBytes, encoding: .utf8) else {
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
                return value
            }
            if byte < 0x20 { throw BridgeHubBindingPersistenceError.invalidPayload }
            if byte == 0x5C {
                index += 1
                guard index < bytes.count else { throw BridgeHubBindingPersistenceError.invalidPayload }
                switch bytes[index] {
                case 0x22, 0x5C, 0x2F, 0x62, 0x66, 0x6E, 0x72, 0x74:
                    index += 1
                case 0x75:
                    let firstUnit = try parseHexQuad(at: index + 1)
                    index += 5
                    if (0xD800...0xDBFF).contains(firstUnit) {
                        guard index + 5 < bytes.count,
                              bytes[index] == 0x5C, bytes[index + 1] == 0x75 else {
                            throw BridgeHubBindingPersistenceError.invalidPayload
                        }
                        let secondUnit = try parseHexQuad(at: index + 2)
                        guard (0xDC00...0xDFFF).contains(secondUnit) else {
                            throw BridgeHubBindingPersistenceError.invalidPayload
                        }
                        index += 6
                    } else if (0xDC00...0xDFFF).contains(firstUnit) {
                        throw BridgeHubBindingPersistenceError.invalidPayload
                    }
                default:
                    throw BridgeHubBindingPersistenceError.invalidPayload
                }
            } else {
                index += 1
            }
        }
        throw BridgeHubBindingPersistenceError.invalidPayload
    }

    private func parseHexQuad(at offset: Int) throws -> UInt16 {
        guard offset >= 0, offset + 4 <= bytes.count else {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
        var value: UInt16 = 0
        for byte in bytes[offset..<(offset + 4)] {
            let digit: UInt16
            switch byte {
            case 0x30...0x39: digit = UInt16(byte - 0x30)
            case 0x41...0x46: digit = UInt16(byte - 0x41 + 10)
            case 0x61...0x66: digit = UInt16(byte - 0x61 + 10)
            default: throw BridgeHubBindingPersistenceError.invalidPayload
            }
            value = (value << 4) | digit
        }
        return value
    }

    private mutating func parsePrimitive() throws {
        let start = index
        while index < bytes.count,
              !isWhitespace(bytes[index]),
              bytes[index] != 0x2C, bytes[index] != 0x5D, bytes[index] != 0x7D {
            index += 1
        }
        guard index > start else { throw BridgeHubBindingPersistenceError.invalidPayload }
        let token = String(decoding: bytes[start..<index], as: UTF8.self)
        if token == "true" || token == "false" || token == "null" { return }
        guard isValidJSONNumber(token) else {
            throw BridgeHubBindingPersistenceError.invalidPayload
        }
        if token.contains(".") || token.contains("e") || token.contains("E") {
            // Defer valid non-integer numbers until duplicate keys are checked so
            // malformed JSON still wins, duplicate-key JSON remains distinguishable.
            unsupportedNumberFound = true
        }
    }

    private func isValidJSONNumber(_ token: String) -> Bool {
        let digits = Array(token.utf8)
        var cursor = 0
        if cursor < digits.count && digits[cursor] == 0x2D { cursor += 1 }
        guard cursor < digits.count else { return false }

        if digits[cursor] == 0x30 {
            cursor += 1
            if cursor < digits.count && (0x30...0x39).contains(digits[cursor]) { return false }
        } else if (0x31...0x39).contains(digits[cursor]) {
            while cursor < digits.count && (0x30...0x39).contains(digits[cursor]) { cursor += 1 }
        } else {
            return false
        }

        if cursor < digits.count && digits[cursor] == 0x2E {
            cursor += 1
            let fractionStart = cursor
            while cursor < digits.count && (0x30...0x39).contains(digits[cursor]) { cursor += 1 }
            if cursor == fractionStart { return false }
        }

        if cursor < digits.count && (digits[cursor] == 0x65 || digits[cursor] == 0x45) {
            cursor += 1
            if cursor < digits.count && (digits[cursor] == 0x2B || digits[cursor] == 0x2D) { cursor += 1 }
            let exponentStart = cursor
            while cursor < digits.count && (0x30...0x39).contains(digits[cursor]) { cursor += 1 }
            if cursor == exponentStart { return false }
        }
        return cursor == digits.count
    }

    private mutating func skipWhitespace() {
        while index < bytes.count && isWhitespace(bytes[index]) { index += 1 }
    }

    private func isWhitespace(_ byte: UInt8) -> Bool {
        byte == 0x20 || byte == 0x09 || byte == 0x0A || byte == 0x0D
    }

    private mutating func consume(_ byte: UInt8) -> Bool {
        guard index < bytes.count, bytes[index] == byte else { return false }
        index += 1
        return true
    }
}

public struct BridgeDeviceCredential: Equatable, Sendable {
    public let deviceId: String
    public let hmacSecret: Data

    public init(deviceId: String, hmacSecret: Data) throws {
        let units = deviceId.utf16.count
        guard (8...128).contains(units),
              deviceId.unicodeScalars.allSatisfy({
                  $0.value <= 0xFFFF &&
                  (CharacterSet.alphanumerics.contains($0) ||
                   $0 == "-" || $0 == "_" || $0 == ".")
              }) else {
            throw BridgeCredentialStoreError.invalidDeviceIdentifier
        }
        guard hmacSecret.count == 32 else {
            throw BridgeCredentialStoreError.invalidSecret
        }
        self.deviceId = deviceId
        self.hmacSecret = hmacSecret
    }
}

public enum BridgeCredentialStoreError: Error, Equatable, Sendable {
    case invalidDeviceIdentifier
    case invalidSecret
    case biometricProtectionUnavailable
    case credentialAlreadyExists
    case credentialNotFound
    case authenticationCancelled
    case authenticationFailed
    case keychainFailure(status: Int32)
}

/// Stores one paired-device HMAC secret as a device-only Keychain item.
/// The item is bound to the currently enrolled biometric set; adding/removing
/// biometrics invalidates access rather than silently weakening protection.
public final class KeychainBridgeCredentialStore {
    private let service: String

    public init(service: String = "com.micronizationlab.glafira.bridge") {
        self.service = service
    }

    public func store(
        _ credential: BridgeDeviceCredential,
        ownerConfirmationReason: String
    ) async throws {
        try await OwnerBiometricAuthenticator().authenticate(reason: ownerConfirmationReason)

        var accessError: Unmanaged<CFError>?
        guard let access = SecAccessControlCreateWithFlags(
            nil,
            kSecAttrAccessibleWhenUnlockedThisDeviceOnly,
            .biometryCurrentSet,
            &accessError
        ) else {
            throw BridgeCredentialStoreError.biometricProtectionUnavailable
        }

        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: credential.deviceId,
            kSecValueData as String: credential.hmacSecret,
            kSecAttrAccessControl as String: access,
            kSecUseDataProtectionKeychain as String: true
        ]

        let status = SecItemAdd(query as CFDictionary, nil)
        if status == errSecDuplicateItem {
            throw BridgeCredentialStoreError.credentialAlreadyExists
        }
        guard status == errSecSuccess else {
            throw BridgeCredentialStoreError.keychainFailure(status: status)
        }
    }

    /// Returns account identifiers only; secret bytes are never requested or exposed.
    /// This lets the native shell render paired-device state without a biometric prompt.
    public func listDeviceIds() throws -> [String] {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecReturnAttributes as String: true,
            kSecMatchLimit as String: kSecMatchLimitAll,
            kSecUseDataProtectionKeychain as String: true
        ]
        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        if status == errSecItemNotFound { return [] }
        guard status == errSecSuccess, let rows = result as? [[String: Any]] else {
            throw BridgeCredentialStoreError.keychainFailure(status: status)
        }
        let identifiers = rows.compactMap { $0[kSecAttrAccount as String] as? String }
        guard identifiers.allSatisfy({ (8...128).contains($0.utf16.count) }) else {
            throw BridgeCredentialStoreError.invalidDeviceIdentifier
        }
        return Array(Set(identifiers)).sorted()
    }

    /// Keychain presents the system biometric prompt. No secret is returned
    /// until the current biometric set has authenticated successfully.
    public func load(
        deviceId: String,
        reason: String,
        context: LAContext = LAContext()
    ) throws -> BridgeDeviceCredential {
        guard !reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw BridgeCredentialStoreError.authenticationFailed
        }

        var query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: deviceId,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
            kSecUseAuthenticationContext as String: context,
            kSecUseOperationPrompt as String: reason,
            kSecUseDataProtectionKeychain as String: true
        ]

        var result: CFTypeRef?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        query.removeAll()

        if status == errSecItemNotFound {
            throw BridgeCredentialStoreError.credentialNotFound
        }
        if status == errSecUserCanceled || status == errSecAuthFailed {
            throw status == errSecUserCanceled
                ? BridgeCredentialStoreError.authenticationCancelled
                : BridgeCredentialStoreError.authenticationFailed
        }
        guard status == errSecSuccess, let secret = result as? Data else {
            throw BridgeCredentialStoreError.keychainFailure(status: status)
        }
        return try BridgeDeviceCredential(deviceId: deviceId, hmacSecret: secret)
    }

    /// Deletes only the selected paired device credential. Callers must gate
    /// this operation behind a fresh owner-biometric confirmation.
    public func delete(
        deviceId: String,
        ownerConfirmationReason: String
    ) async throws {
        try await OwnerBiometricAuthenticator().authenticate(reason: ownerConfirmationReason)

        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: deviceId,
            kSecUseDataProtectionKeychain as String: true
        ]
        let status = SecItemDelete(query as CFDictionary)
        if status == errSecItemNotFound {
            throw BridgeCredentialStoreError.credentialNotFound
        }
        guard status == errSecSuccess else {
            throw BridgeCredentialStoreError.keychainFailure(status: status)
        }
    }
}

public extension Notification.Name {
    static let glafiraBridgeCredentialDidChange = Notification.Name("com.micronizationlab.glafira.bridgeCredentialDidChange")
}
