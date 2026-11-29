import XCTest
@testable import GlafiraBridgeKit

private struct LegacyCodableBinding: Codable {
    let desktopHubId: String
    let endpoint: String
    let certificateSHA256: String
    let scopes: [String]
    let enrolledAtEpochMs: Int64
    let expiresAtEpochMs: Int64
}

final class BridgeHubBindingTests: XCTestCase {
    private let endpoint = "https://192.168.1.20:8443/bridge/v1"
    private let pin = String(repeating: "a", count: 64)
    private let enrolledAt: Int64 = 1_700_000_000_000
    private let oneHour: Int64 = 60 * 60 * 1_000

    private func binding(
        hubId: String? = nil,
        endpoint: String? = nil,
        pin: String? = nil,
        scopes: [String] = ["project.read", "ownership.read"],
        enrolledAt: Int64? = nil,
        expiresAt: Int64? = nil
    ) throws -> BridgeHubBinding {
        try BridgeHubBinding(
            desktopHubId: hubId ?? "desktop-hub-0001",
            endpoint: endpoint ?? self.endpoint,
            certificateSHA256: pin ?? self.pin,
            scopes: scopes,
            enrolledAtEpochMs: enrolledAt ?? self.enrolledAt,
            expiresAtEpochMs: expiresAt ?? self.enrolledAt + oneHour
        )
    }

    func testAcceptsAndCanonicalizesWindowsHubBinding() throws {
        let value = try binding()
        XCTAssertEqual(value.scopes, ["ownership.read", "project.read"])
        XCTAssertEqual(value.endpoint, endpoint)
        XCTAssertEqual(value.certificateSHA256, pin)
        XCTAssertEqual(value.transportOrigin, "https://192.168.1.20:8443")
    }

    private func codableRoundTrip<T: Codable>(_ value: T) throws -> T {
        let data = try JSONEncoder().encode(value)
        return try JSONDecoder().decode(T.self, from: data)
    }

    func testPublicCodableCompatibilityRemainsAvailableForExistingClients() throws {
        let original = try binding()
        let encoded = try JSONEncoder().encode(original)
        let decoded: BridgeHubBinding = try codableRoundTrip(original)
        XCTAssertEqual(decoded, original)

        let root = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        XCTAssertEqual(Set(root.keys), Set([
            "desktopHubId",
            "endpoint",
            "certificateSHA256",
            "scopes",
            "enrolledAtEpochMs",
            "expiresAtEpochMs"
        ]))
    }

    func testCodableDecoderPreservesFieldErrorsAndRejectsInvalidBinding() throws {
        let encoded = String(data: try JSONEncoder().encode(binding()), encoding: .utf8)!
        let malformedField = encoded.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":42"#
        )
        XCTAssertThrowsError(try JSONDecoder().decode(
            BridgeHubBinding.self, from: Data(malformedField.utf8)
        )) { error in
            guard case DecodingError.typeMismatch = error else {
                return XCTFail("Expected the original field typeMismatch, got: \(error)")
            }
        }

        var invalidObject = try XCTUnwrap(JSONSerialization.jsonObject(
            with: Data(encoded.utf8)
        ) as? [String: Any])
        invalidObject["endpoint"] = "https://8.8.8.8:8443/bridge/v1"
        let invalidEndpoint = try JSONSerialization.data(withJSONObject: invalidObject)
        XCTAssertThrowsError(try JSONDecoder().decode(
            BridgeHubBinding.self, from: invalidEndpoint
        )) { error in
            guard case DecodingError.dataCorrupted(let context) = error else {
                return XCTFail("Expected model validation dataCorrupted, got: \(error)")
            }
            XCTAssertEqual(context.underlyingError as? BridgeHubBindingError, .invalidBinding)
        }
    }

    func testCodableDecoderMigratesLegacyUnreservedEndpointEscapes() throws {
        let encoded = String(data: try JSONEncoder().encode(binding()), encoding: .utf8)!
        let legacy = encoded.replacingOccurrences(of: "/bridge/v1", with: "/b%72idge/v1")
        let decoded = try JSONDecoder().decode(BridgeHubBinding.self, from: Data(legacy.utf8))
        XCTAssertEqual(decoded.endpoint, endpoint)
    }

    func testCanonicalizesSchemeAndHostAndProvidesTransportOrigin() throws {
        let value = try binding(endpoint: "HTTPS://192.168.1.20:8443/bridge/v1")
        XCTAssertEqual(value.endpoint, endpoint)
        XCTAssertEqual(value.transportOrigin, "https://192.168.1.20:8443")
    }

    func testRejectsPercentEncodedAliasesOfCanonicalHubPath() {
        for path in [
            "/b%72idge/v1",
            "/bridge/%76%31",
            "/%62ridge/v1"
        ] {
            XCTAssertThrowsError(
                try binding(endpoint: "https://192.168.1.20:8443\(path)"),
                "Unexpectedly accepted noncanonical encoded path: \(path)"
            ) { error in
                XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
            }
        }
    }

    func testCanonicalizesEquivalentIPv6SpellingsAndChecksUniqueLocalPrefixBits() throws {
        let compressed = try binding(endpoint: "HTTPS://[FD12:3456:789A::1]:8443/bridge/v1")
        let expanded = try binding(endpoint: "https://[fd12:3456:789a:0000:0000:0000:0000:0001]:8443/bridge/v1")
        XCTAssertEqual(compressed.endpoint, "https://[fd12:3456:789a::1]:8443/bridge/v1")
        XCTAssertEqual(expanded.endpoint, compressed.endpoint)
        XCTAssertEqual(expanded, compressed)
        XCTAssertThrowsError(try binding(endpoint: "https://[fe80::1]:8443/bridge/v1"))
    }

    func testRejectsPublicLoopbackAndHostnameEndpoints() {
        for invalid in [
            "https://8.8.8.8:8443/bridge/v1",
            "https://127.0.0.1:8443/bridge/v1",
            "https://localhost:8443/bridge/v1",
            "https://example.com:8443/bridge/v1",
            "http://192.168.1.20:8443/bridge/v1"
        ] {
            XCTAssertThrowsError(try binding(endpoint: invalid), "Unexpectedly accepted (invalid)")
        }
    }

    func testDefaultsToWindowsHubPortAndRejectsPrivilegedPorts() throws {
        let defaulted = try binding(endpoint: "https://192.168.1.20/bridge/v1")
        XCTAssertEqual(defaulted.endpoint, "https://192.168.1.20:8443/bridge/v1")
        XCTAssertNoThrow(try binding(endpoint: "https://192.168.1.20:1024/bridge/v1"))
        XCTAssertThrowsError(try binding(endpoint: "https://192.168.1.20:443/bridge/v1"))
    }

    func testHubIdentifierMatchesWindowsHostLengthAndCharacterPolicy() throws {
        XCTAssertThrowsError(try binding(hubId: "hub-1"))
        let value = try binding(hubId: "hub.id-0001")
        XCTAssertEqual(value.desktopHubId, "hub.id-0001")
    }

    func testOversizedScopeListIsRejected() {
        XCTAssertThrowsError(try binding(scopes: Array(repeating: "project.read", count: 33)))
    }

    func testRejectsWrongPathAndNoncanonicalPin() {
        XCTAssertThrowsError(try binding(endpoint: "https://192.168.1.20:8443/bridge/v1/requests"))
        XCTAssertThrowsError(try binding(pin: pin.uppercased()))
        let nonASCIIHexWith64UTF8Bytes = String(repeating: "a", count: 61) + "Ａ"
        XCTAssertEqual(nonASCIIHexWith64UTF8Bytes.utf8.count, 64)
        XCTAssertThrowsError(try binding(pin: nonASCIIHexWith64UTF8Bytes))
    }

    func testRejectsScopesOutsideWindowsEnrollmentPolicy() {
        XCTAssertThrowsError(try binding(scopes: ["desktop.task.delete"]))
        XCTAssertThrowsError(try binding(scopes: ["project.read", "project.read"]))
        XCTAssertThrowsError(try binding(scopes: []))
    }

    func testAcceptsWindowsSupportedScopes() throws {
        let supported = [
            "approval.request", "conversation.append", "conversation.read",
            "desktop.task.claim", "desktop.task.result", "ownership.read", "project.read"
        ]
        let value = try binding(scopes: supported)
        XCTAssertEqual(value.scopes, supported.sorted())
        let persisted = try BridgeHubBindingPersistence.encode(value)
        XCTAssertEqual(try BridgeHubBindingPersistence.decode(persisted).scopes, supported.sorted())
    }

    func testRejectsTimestampOutsideWindowsDateTimeOffsetRange() {
        XCTAssertThrowsError(try binding(enrolledAt: 253_402_300_800_000))
        XCTAssertThrowsError(try binding(expiresAt: 253_402_300_800_000))
    }

    func testRequiresWindowsCredentialLifetimeBetweenOneHourAnd365Days() throws {
        XCTAssertNoThrow(try binding(expiresAt: enrolledAt + oneHour))
        XCTAssertNoThrow(try binding(expiresAt: enrolledAt + 365 * 24 * 60 * 60 * 1_000))
        XCTAssertThrowsError(try binding(expiresAt: enrolledAt + oneHour - 1))
        XCTAssertThrowsError(try binding(expiresAt: enrolledAt + 365 * 24 * 60 * 60 * 1_000 + 1))
    }

    func testPersistedBindingRoundTripsThroughBoundedPersistenceAPI() throws {
        let original = try binding()
        let persisted = try BridgeHubBindingPersistence.encode(original)
        XCTAssertEqual(try BridgeHubBindingPersistence.decode(persisted), original)
    }

    func testPersistenceUsesCallerSuppliedBindingRatherThanFixedFixture() throws {
        let distinct = try binding(
            hubId: "desktop-hub-0002",
            endpoint: "https://192.168.1.21:8443/bridge/v1",
            pin: String(repeating: "b", count: 64),
            scopes: ["project.read"],
            enrolledAt: enrolledAt + 1_000,
            expiresAt: enrolledAt + 1_000 + oneHour
        )
        let encoded = try BridgeHubBindingPersistence.encode(distinct)
        XCTAssertNotEqual(encoded, try BridgeHubBindingPersistence.encode(binding()))
        let decoded = try BridgeHubBindingPersistence.decode(encoded)
        XCTAssertEqual(decoded, distinct)
        XCTAssertEqual(decoded.desktopHubId, "desktop-hub-0002")
        XCTAssertEqual(decoded.endpoint, "https://192.168.1.21:8443/bridge/v1")
        XCTAssertEqual(decoded.certificateSHA256, String(repeating: "b", count: 64))
        XCTAssertEqual(decoded.scopes, ["project.read"])
    }

    func testPersistenceReadsLegacyCodableRootAndWritesVersionedEnvelope() throws {
        let original = try binding()
        // Pin the former Codable wire keys independently of the current writer.
        let legacyJSON = #"{"desktopHubId":"desktop-hub-0001","endpoint":"\#(endpoint)","certificateSHA256":"\#(pin)","scopes":["ownership.read","project.read"],"enrolledAtEpochMs":\#(enrolledAt),"expiresAtEpochMs":\#(enrolledAt + oneHour)}"#
        let legacyData = Data(legacyJSON.utf8)

        XCTAssertEqual(try BridgeHubBindingPersistence.decode(legacyData), original)
        let legacyWithUnexpectedField = String(legacyJSON.dropLast()) + #","unexpected":true}"#
        XCTAssertThrowsError(
            try BridgeHubBindingPersistence.decode(Data(legacyWithUnexpectedField.utf8))
        ) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        let rewritten = try BridgeHubBindingPersistence.encode(BridgeHubBindingPersistence.decode(legacyData))
        let rewrittenObject = try XCTUnwrap(JSONSerialization.jsonObject(with: rewritten) as? [String: Any])
        XCTAssertEqual(rewrittenObject["schemaVersion"] as? Int, BridgeHubBindingPersistence.currentSchemaVersion)
        XCTAssertNotNil(rewrittenObject["desktopHubId"])
        XCTAssertNil(rewrittenObject["binding"])
        let legacyClientValue = try JSONDecoder().decode(LegacyCodableBinding.self, from: rewritten)
        XCTAssertEqual(legacyClientValue.desktopHubId, original.desktopHubId)
        XCTAssertEqual(legacyClientValue.endpoint, original.endpoint)
        XCTAssertEqual(legacyClientValue.certificateSHA256, original.certificateSHA256)
        XCTAssertEqual(legacyClientValue.scopes, original.scopes)
        XCTAssertEqual(legacyClientValue.enrolledAtEpochMs, original.enrolledAtEpochMs)
        XCTAssertEqual(legacyClientValue.expiresAtEpochMs, original.expiresAtEpochMs)
    }

    func testPersistenceRejectsInvalidBindingFields() throws {
        let encoded = try BridgeHubBindingPersistence.encode(binding())
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        root["endpoint"] = "https://8.8.8.8:8443/bridge/v1"
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: root))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
        root["endpoint"] = endpoint
        root["scopes"] = ["project.read", "unsupported.scope"]
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: root))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
    }

    func testPersistenceRoundTripsCanonicalBindingWithStableKeyOrder() throws {
        let original = try binding(endpoint: "HTTPS://192.168.1.20:8443/bridge/v1")
        let encoded = try BridgeHubBindingPersistence.encode(original)
        XCTAssertLessThanOrEqual(encoded.count, BridgeHubBindingPersistence.maximumPayloadBytes)
        let decoded = try BridgeHubBindingPersistence.decode(encoded)
        XCTAssertEqual(decoded, original)
        XCTAssertEqual(decoded.endpoint, endpoint)
        let expected = #"{"certificateSHA256":"\#(pin)","desktopHubId":"desktop-hub-0001","endpoint":"\#(endpoint)","enrolledAtEpochMs":\#(enrolledAt),"expiresAtEpochMs":\#(enrolledAt + oneHour),"schemaVersion":1,"scopes":["ownership.read","project.read"]}"#
        XCTAssertEqual(String(data: encoded, encoding: .utf8), expected)
    }

    func testPersistenceRejectsUnknownEnvelopeAndBindingFields() throws {
        let encoded = try BridgeHubBindingPersistence.encode(binding())
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        root["unexpected"] = true
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: root))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
        root.removeValue(forKey: "unexpected")
        root["unexpectedBindingField"] = "must-not-be-ignored"
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: root))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
    }

    func testPersistenceRejectsAliasesInsideNestedVersionedBinding() throws {
        let encoded = try BridgeHubBindingPersistence.encode(binding())
        var nested = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        nested.removeValue(forKey: "schemaVersion")
        nested["hubEndpoint"] = nested.removeValue(forKey: "endpoint")
        let envelope: [String: Any] = [
            "schemaVersion": BridgeHubBindingPersistence.currentSchemaVersion,
            "binding": nested
        ]
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(
            JSONSerialization.data(withJSONObject: envelope)
        )) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
    }

    func testPersistenceMigratesLegacyBindingWithRemappedJSONKeys() throws {
        let legacy = #"{"hubId":"desktop-hub-0001","hubEndpoint":"https://192.168.1.20:8443/bridge/v1","pin":"\#(pin)","permissions":["ownership.read","project.read"],"enrolled":\#(enrolledAt),"expires":\#(enrolledAt + oneHour)}"#
        let mapping = [
            "hubId": "desktopHubId",
            "hubEndpoint": "endpoint",
            "pin": "certificateSHA256",
            "permissions": "scopes",
            "enrolled": "enrolledAtEpochMs",
            "expires": "expiresAtEpochMs"
        ]
        let decoded = try BridgeHubBindingPersistence.decode(Data(legacy.utf8), keyMapping: mapping)
        XCTAssertEqual(decoded, try binding())

        let nested = #"{"schemaVersion":1,"binding":{"hubId":"desktop-hub-0001","hubEndpoint":"https://192.168.1.20:8443/bridge/v1","pin":"\#(pin)","permissions":["ownership.read","project.read"],"enrolled":\#(enrolledAt),"expires":\#(enrolledAt + oneHour)}}"#
        XCTAssertEqual(
            try BridgeHubBindingPersistence.decode(Data(nested.utf8), keyMapping: mapping),
            try binding()
        )
    }

    func testProductionDecoderCopiesInputBeforeJSONMaterialization() throws {
        let original = Data(String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!.utf8)
        let mutableInput = NSMutableData(data: original)
        var parserInput: Data?
        let decoded = try BridgeHubBindingPersistence.decode(mutableInput as Data, parseJSON: { snapshot in
            parserInput = snapshot
            mutableInput.setData(Data("{}".utf8))
            return try JSONSerialization.jsonObject(with: snapshot)
        })
        XCTAssertEqual(parserInput, original)
        XCTAssertEqual(decoded, try binding())
    }

    func testPersistencePreservesExplicitTimestampFieldMapping() throws {
        let decoded = try BridgeHubBindingPersistence.decode(BridgeHubBindingPersistence.encode(binding()))
        XCTAssertEqual(decoded.enrolledAtEpochMs, enrolledAt)
        XCTAssertEqual(decoded.expiresAtEpochMs, enrolledAt + oneHour)
    }

    func testPersistenceRejectsDuplicateDecodedJSONMemberNames() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let duplicateEnvelope = validJSON.replacingOccurrences(
            of: #""schemaVersion":1"#,
            with: #""schemaVersion":1,"schemaVersion":1"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(duplicateEnvelope.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .duplicateJSONKey)
        }

    }

    func testPersistenceMapsMalformedJSONAndUnsupportedVersionToSpecificErrors() throws {
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data("{".utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
        XCTAssertNoThrow(try BridgeHubBindingPersistence.validatePayloadSize(Data()))
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data())) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
        var envelope = try XCTUnwrap(JSONSerialization.jsonObject(
            with: BridgeHubBindingPersistence.encode(binding())
        ) as? [String: Any])
        envelope["schemaVersion"] = 99
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: envelope))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        envelope["schemaVersion"] = true
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: envelope))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
    }

    func testPersistenceRejectsInt64MaxTimestampAsInvalidBindingWithoutDoubleRounding() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let maximumInt64 = validJSON.replacingOccurrences(
            of: #""enrolledAtEpochMs":\#(enrolledAt)"#,
            with: #""enrolledAtEpochMs":9223372036854775807"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(maximumInt64.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
    }

    func testPersistencePreservesInt64MaximumTimestampValidationError() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let payload = validJSON.replacingOccurrences(
            of: "\"enrolledAtEpochMs\":\(enrolledAt)",
            with: "\"enrolledAtEpochMs\":\(Int64.max)"
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(payload.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
        let negativeTimestamp = validJSON.replacingOccurrences(
            of: "\"enrolledAtEpochMs\":\(enrolledAt)",
            with: "\"enrolledAtEpochMs\":\(Int64.min)"
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(negativeTimestamp.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
    }

    func testPersistenceRejectsNonIntegerNumericTokens() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let expiresAt = enrolledAt + oneHour
        let invalidVariants = [
            validJSON.replacingOccurrences(of: "\"schemaVersion\":1", with: "\"schemaVersion\":1.0"),
            validJSON.replacingOccurrences(of: "\"schemaVersion\":1", with: "\"schemaVersion\":1e0"),
            validJSON.replacingOccurrences(of: "\"enrolledAtEpochMs\":\(enrolledAt)", with: "\"enrolledAtEpochMs\":\(enrolledAt).0"),
            validJSON.replacingOccurrences(of: "\"expiresAtEpochMs\":\(expiresAt)", with: "\"expiresAtEpochMs\":\(expiresAt)e0"),
            validJSON.replacingOccurrences(of: "\"schemaVersion\":1", with: "\"schemaVersion\":1E+0"),
            validJSON.replacingOccurrences(of: "\"enrolledAtEpochMs\":\(enrolledAt)", with: "\"enrolledAtEpochMs\":\(enrolledAt).000"),
            validJSON.replacingOccurrences(of: "\"enrolledAtEpochMs\":\(enrolledAt)", with: "\"enrolledAtEpochMs\":9223372036854775808")
        ]
        for payload in invalidVariants {
            XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(payload.utf8))) { error in
                XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
            }
        }
    }

    func testPersistenceAcceptsWhitespaceBeforeIntegerPrimitives() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let variants = [
            validJSON.replacingOccurrences(of: #""schemaVersion":1"#, with: #""schemaVersion":   1"#),
            validJSON.replacingOccurrences(of: "\"enrolledAtEpochMs\":\(enrolledAt)", with: "\"enrolledAtEpochMs\":   \(enrolledAt)"),
            validJSON.replacingOccurrences(of: "\"expiresAtEpochMs\":\(enrolledAt + oneHour)", with: "\"expiresAtEpochMs\":   \(enrolledAt + oneHour)")
        ]
        for variant in variants {
            XCTAssertEqual(try BridgeHubBindingPersistence.decode(Data(variant.utf8)), try binding())
        }
    }

    func testPersistenceEnforcesExactPayloadAndNestingBoundaries() throws {
        XCTAssertEqual(BridgeHubBindingPersistence.maximumPayloadBytes, 4_096)
        XCTAssertEqual(BridgeHubBindingPersistence.maximumJSONNestingDepth, 16)
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let paddingCount = 4_096 - validJSON.utf8.count
        let exactSize = Data((validJSON + String(repeating: " ", count: paddingCount)).utf8)
        XCTAssertEqual(exactSize.count, 4_096)
        XCTAssertNoThrow(try BridgeHubBindingPersistence.decode(exactSize))
        let snapshotBinding = try BridgeHubBindingPersistence.decode(
            Data("not-json".utf8),
            makeSnapshot: { _ in Data(validJSON.utf8) }
        )
        XCTAssertEqual(snapshotBinding, try binding(),
            "Within-limit decoding must validate and deserialize the owned snapshot, not the caller's original bytes")
        let oneByteOver = Data(exactSize + Data([0x20]))
        XCTAssertEqual(oneByteOver.count, 4_097)
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(oneByteOver)) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooLarge)
        }
        XCTAssertThrowsError(try BridgeHubBindingPersistence.validatePayloadSize(oneByteOver)) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooLarge)
        }
        var snapshotCreated = false
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(oneByteOver, makeSnapshot: { input in
            snapshotCreated = true
            return input
        })) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooLarge)
        }
        XCTAssertFalse(snapshotCreated, "Oversized input must be rejected before creating an owned snapshot")

        let atLimit = String(repeating: "[", count: 16) + "0" + String(repeating: "]", count: 16)
        let overLimit = String(repeating: "[", count: 17) + "0" + String(repeating: "]", count: 17)
        XCTAssertNoThrow(try BridgeHubBindingPersistence.validateJSONStructure(Data(atLimit.utf8)))
        XCTAssertThrowsError(try BridgeHubBindingPersistence.validateJSONStructure(Data(overLimit.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooDeep)
        }
        let objectAtLimit = String(repeating: #"{"k":"#, count: 16) + "0" + String(repeating: "}", count: 16)
        let objectOverLimit = String(repeating: #"{"k":"#, count: 17) + "0" + String(repeating: "}", count: 17)
        XCTAssertNoThrow(try BridgeHubBindingPersistence.validateJSONStructure(Data(objectAtLimit.utf8)))
        XCTAssertThrowsError(try BridgeHubBindingPersistence.validateJSONStructure(Data(objectOverLimit.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooDeep)
        }

        let fifteenNestedArrays = String(repeating: "[", count: 15) + "0" + String(repeating: "]", count: 15)
        let sixteenNestedArrays = String(repeating: "[", count: 16) + "0" + String(repeating: "]", count: 16)
        let decoderAtLimit = validJSON.replacingOccurrences(
            of: #""schemaVersion":1"#,
            with: #""schemaVersion":\#(fifteenNestedArrays)"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(decoderAtLimit.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
        let decoderOverLimit = validJSON.replacingOccurrences(
            of: #""schemaVersion":1"#,
            with: #""schemaVersion":\#(sixteenNestedArrays)"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(decoderOverLimit.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooDeep)
        }
        var parserCalled = false
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(
            Data(decoderOverLimit.utf8),
            makeSnapshot: { $0 },
            parseJSON: { _ in parserCalled = true; return [String: Any]() }
        )) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .payloadTooDeep)
        }
        XCTAssertFalse(parserCalled, "Over-depth input must be rejected before JSON materialization")
    }

    func testPersistenceDetectsEscapedDuplicateKeysAndPrefersSyntaxErrors() throws {
        let validJSON = String(data: try BridgeHubBindingPersistence.encode(binding()), encoding: .utf8)!
        let escapedDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","\u0064esktopHubId":"desktop-hub-0001""#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(escapedDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .duplicateJSONKey)
        }

        let pairedSurrogateDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","😀":"first","\uD83D\uDE00":"second""#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(pairedSurrogateDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .duplicateJSONKey)
        }

        let malformedDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","desktopHubId""#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(malformedDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        let invalidPrimitiveDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","desktopHubId":tru"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(invalidPrimitiveDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
        let duplicateWithTrailingSyntax = escapedDuplicate + " trailing"
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(duplicateWithTrailingSyntax.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        for numeric in ["1.5", "1e2"] {
            let numericDuplicate = validJSON.replacingOccurrences(
                of: #""desktopHubId":"desktop-hub-0001""#,
                with: #""desktopHubId":"desktop-hub-0001","desktopHubId":\#(numeric)"#
            )
            XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(numericDuplicate.utf8))) { error in
                XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .duplicateJSONKey)
            }
        }

        for malformedNumber in ["1.", "1e", "1e+"] {
            let malformedDuplicate = validJSON.replacingOccurrences(
                of: #""desktopHubId":"desktop-hub-0001""#,
                with: #""desktopHubId":"desktop-hub-0001","desktopHubId":\#(malformedNumber)"#
            )
            XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(malformedDuplicate.utf8))) { error in
                XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
            }
        }

        let loneSurrogateDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","desktopHubId":"\uDC00""#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(loneSurrogateDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        var invalidUTF8Duplicate = Data(validJSON.utf8)
        let originalMember = Data(#""desktopHubId":"desktop-hub-0001""#.utf8)
        let memberRange = try XCTUnwrap(invalidUTF8Duplicate.range(of: originalMember))
        let duplicatePrefix = Data(#""desktopHubId":"desktop-hub-0001","desktopHubId":""#.utf8)
        invalidUTF8Duplicate.replaceSubrange(memberRange, with: duplicatePrefix + Data([0xFF, 0x22]))
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(invalidUTF8Duplicate)) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }

        let leadingZeroDuplicate = validJSON.replacingOccurrences(
            of: #""desktopHubId":"desktop-hub-0001""#,
            with: #""desktopHubId":"desktop-hub-0001","desktopHubId":01"#
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(leadingZeroDuplicate.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingPersistenceError, .invalidPayload)
        }
    }

    func testJSONScannerComparesDecodedUTF8MemberNamesWithoutUnicodeNormalization() throws {
        let distinctNames = #"{"é":1,"é":1}"#
        XCTAssertNoThrow(try BridgeHubBindingPersistence.validateJSONStructure(Data(distinctNames.utf8)))
    }

    func testPersistenceDecodeCanonicalizesEndpointBeforeReturning() throws {
        let encoded = try BridgeHubBindingPersistence.encode(binding())
        var root = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        root["endpoint"] = "HTTPS://192.168.1.20:8443/bridge/v1"
        let decoded = try BridgeHubBindingPersistence.decode(JSONSerialization.data(withJSONObject: root))
        XCTAssertEqual(decoded.endpoint, endpoint)
        XCTAssertEqual(decoded.transportOrigin, "https://192.168.1.20:8443")
    }

    func testPersistenceRejectsPercentEncodedEndpointAliasesBeforeCanonicalStorage() throws {
        let encoded = try BridgeHubBindingPersistence.encode(binding())
        for path in ["/b%72idge/v1", "/bridge/%76%31"] {
            var root = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
            root["endpoint"] = "https://192.168.1.20:8443\(path)"
            let payload = try JSONSerialization.data(withJSONObject: root)
            XCTAssertThrowsError(
                try BridgeHubBindingPersistence.decode(payload),
                "Unexpectedly decoded noncanonical endpoint path: \(path)"
            ) { error in
                XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
            }
        }
    }


    func testLegacyMigrationCanonicalizesUnreservedEndpointEscapesAndRejectsReservedAliases() throws {
        let legacyJSON = #"{"desktopHubId":"desktop-hub-0001","endpoint":"https://192.168.1.20:9443/%62ridge/%76%31","certificateSHA256":"\#(pin)","scopes":["ownership.read","project.read"],"enrolledAtEpochMs":\#(enrolledAt),"expiresAtEpochMs":\#(enrolledAt + oneHour)}"#
        let migrated = try BridgeHubBindingPersistence.decode(Data(legacyJSON.utf8))
        XCTAssertEqual(migrated.endpoint, "https://192.168.1.20:9443/bridge/v1")

        let reservedAlias = legacyJSON.replacingOccurrences(
            of: "/%62ridge/%76%31",
            with: "/bridge%2Fv1"
        )
        XCTAssertThrowsError(try BridgeHubBindingPersistence.decode(Data(reservedAlias.utf8))) { error in
            XCTAssertEqual(error as? BridgeHubBindingError, .invalidBinding)
        }
    }
}
