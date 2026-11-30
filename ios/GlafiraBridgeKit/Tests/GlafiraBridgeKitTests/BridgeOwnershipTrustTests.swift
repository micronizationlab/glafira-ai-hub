import CryptoKit
import XCTest
@testable import GlafiraBridgeKit

final class BridgeOwnershipTrustTests: XCTestCase {
    private let privateKey = P256.Signing.PrivateKey()

    private var publicKey: Data { privateKey.publicKey.derRepresentation }
    private var fingerprint: String {
        SHA256.hash(data: publicKey).map { String(format: "%02x", $0) }.joined()
    }

    private func key(
        ownerCoreId: String = "owner-core-0001",
        epoch: Int64 = 7,
        fingerprint: String? = nil,
        publicKey: Data? = nil
    ) throws -> BridgeOwnershipTrustedSigningKey {
        try BridgeOwnershipTrustedSigningKey(
            ownerCoreId: ownerCoreId,
            signingKeyEpoch: epoch,
            signingPublicKeySHA256: fingerprint ?? self.fingerprint,
            derEncodedPublicKey: publicKey ?? self.publicKey
        )
    }

    func testAcceptsCanonicalP256TrustAnchor() throws {
        XCTAssertTrue(BridgeOwnershipTrustValidation.isValid(try key()))
        XCTAssertNoThrow(try key().validate())
    }

    func testRejectsFingerprintSubstitutionAndNoncanonicalHex() throws {
        XCTAssertThrowsError(try key(fingerprint: String(repeating: "f", count: 64))) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
        XCTAssertThrowsError(try key(fingerprint: fingerprint.uppercased())) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
        XCTAssertTrue(BridgeOwnershipTrustValidation.isCanonicalFingerprint(String(repeating: "a", count: 64)))
        XCTAssertFalse(BridgeOwnershipTrustValidation.isCanonicalFingerprint(String(repeating: "A", count: 64)))
        XCTAssertFalse(BridgeOwnershipTrustValidation.isCanonicalFingerprint("g" + String(repeating: "0", count: 63)))
    }

    func testRejectsInvalidIdentityEpochAndKeyEncoding() throws {
        XCTAssertThrowsError(try key(ownerCoreId: "short")) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
        XCTAssertThrowsError(try key(ownerCoreId: "owner core 0001")) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
        XCTAssertThrowsError(try key(epoch: 0)) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }

        let invalidDER = Data(repeating: 0x5A, count: publicKey.count)
        let matchingFingerprint = SHA256.hash(data: invalidDER).map { String(format: "%02x", $0) }.joined()
        XCTAssertThrowsError(try key(fingerprint: matchingFingerprint, publicKey: invalidDER)) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
    }

    func testRejectsOversizedDERBeforeCryptographicParsing() throws {
        let oversizedDER = Data(repeating: 0x5A, count: BridgeOwnershipTrustValidation.maximumDEREncodedPublicKeyBytes + 1)
        let matchingFingerprint = SHA256.hash(data: oversizedDER).map { String(format: "%02x", $0) }.joined()
        var parserInvoked = false

        let isValid = BridgeOwnershipTrustValidation.isValid(
            ownerCoreId: "owner-core-0001",
            signingKeyEpoch: 7,
            signingPublicKeySHA256: matchingFingerprint,
            derEncodedPublicKey: oversizedDER,
            publicKeyParser: { _ in
                parserInvoked = true
                return true
            }
        )

        XCTAssertFalse(isValid, "Oversized DER must be rejected by the size guard")
        XCTAssertFalse(parserInvoked, "Oversized DER must be rejected before P-256 parsing")
        XCTAssertThrowsError(try key(fingerprint: matchingFingerprint, publicKey: oversizedDER)) { error in
            XCTAssertEqual(error as? BridgeOwnershipTrustError, .invalidTrustAnchor)
        }
    }
}
