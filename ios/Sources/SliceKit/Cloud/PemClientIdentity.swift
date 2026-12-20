//
//  PemClientIdentity.swift
//
//  Turns a PEM certificate + PEM private key (RSA or EC; PKCS#1, SEC1 or PKCS#8) into a
//  `SecIdentity` usable as a TLS client identity by Network.framework.
//
//  First choice: wrap both into an in-memory PKCS#12 and `SecPKCS12Import` it, which on iOS hands
//  back an identity without touching the keychain (no keychain entitlement involved - a build
//  without `application-identifier` gets -34018 from `SecItemAdd`). Fallback: store key + cert in
//  the app's keychain under one label and read back the identity the keychain forms from them.
//  Used by Anycubic LAN Mode, whose MQTT broker (:9883) demands mutual TLS with the certificate the
//  printer hands out in its `/ctrl` handshake (`devicecrt` / `devicepk`).
//

import CommonCrypto
import CryptoKit
import Foundation
import Security

public enum PemClientIdentityError: LocalizedError, Sendable {
    case badPem(String)
    case unsupportedKey(String)
    case keychain(String, OSStatus)

    public var errorDescription: String? {
        switch self {
        case .badPem(let what): return "Invalid PEM \(what)."
        case .unsupportedKey(let why): return "Unsupported client key: \(why)."
        case .keychain(let step, let status): return "Keychain \(step) failed (\(status))."
        }
    }
}

public enum PemClientIdentity {
    /// Builds (or reuses) the identity for `certPEM` + `keyPEM`. `label` scopes the keychain items so a
    /// printer's identity replaces its own previous one and never another printer's.
    public static func make(certPEM: String, keyPEM: String, label: String) throws -> SecIdentity {
        guard let certDER = pemBlocks(certPEM).first(where: { $0.label.contains("CERTIFICATE") })?.der,
              let cert = SecCertificateCreateWithData(nil, certDER as CFData)
        else { throw PemClientIdentityError.badPem("certificate") }
        guard let keyBlock = pemBlocks(keyPEM).first(where: { $0.label.contains("PRIVATE KEY") }) else {
            throw PemClientIdentityError.badPem("private key")
        }
        do {
            return try importedIdentity(certDER: certDER, keyBlock: keyBlock)
        } catch {
            NSLog("[PemClientIdentity] PKCS#12 import failed (\(error.localizedDescription)); trying the keychain")
        }
        let key = try makePrivateKey(block: keyBlock, cert: cert)

        if let existing = findIdentity(certDER: certDER) { return existing }

        let tag = Data("world.yemyat.slicepilot.clientkey.\(label)".utf8)
        SecItemDelete([kSecClass: kSecClassKey, kSecAttrApplicationTag: tag] as CFDictionary)
        SecItemDelete([kSecClass: kSecClassCertificate, kSecAttrLabel: label] as CFDictionary)

        var status = SecItemAdd([
            kSecClass: kSecClassKey,
            kSecValueRef: key,
            kSecAttrApplicationTag: tag,
            kSecAttrLabel: label,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ] as CFDictionary, nil)
        guard status == errSecSuccess || status == errSecDuplicateItem else {
            throw PemClientIdentityError.keychain("add key", status)
        }
        status = SecItemAdd([
            kSecClass: kSecClassCertificate,
            kSecValueRef: cert,
            kSecAttrLabel: label,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ] as CFDictionary, nil)
        guard status == errSecSuccess || status == errSecDuplicateItem else {
            throw PemClientIdentityError.keychain("add certificate", status)
        }
        guard let identity = findIdentity(certDER: certDER) else {
            throw PemClientIdentityError.keychain("identity lookup", errSecItemNotFound)
        }
        return identity
    }

    private static func findIdentity(certDER: Data) -> SecIdentity? {
        var out: CFTypeRef?
        let status = SecItemCopyMatching([
            kSecClass: kSecClassIdentity,
            kSecReturnRef: true,
            kSecMatchLimit: kSecMatchLimitAll,
        ] as CFDictionary, &out)
        guard status == errSecSuccess, let items = out as? [Any] else { return nil }
        for item in items {
            let identity = item as! SecIdentity
            var c: SecCertificate?
            if SecIdentityCopyCertificate(identity, &c) == errSecSuccess, let c,
               (SecCertificateCopyData(c) as Data) == certDER
            {
                return identity
            }
        }
        return nil
    }

    // MARK: - PEM / DER

    struct PemBlock {
        let label: String
        let der: Data
    }

    static func pemBlocks(_ pem: String) -> [PemBlock] {
        var blocks: [PemBlock] = []
        var label: String?
        var body = ""
        for rawLine in pem.replacingOccurrences(of: "\r", with: "").split(separator: "\n") {
            let line = rawLine.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("-----BEGIN "), line.hasSuffix("-----") {
                label = String(line.dropFirst(11).dropLast(5))
                body = ""
            } else if line.hasPrefix("-----END ") {
                if let l = label, let der = Data(base64Encoded: body) { blocks.append(PemBlock(label: l, der: der)) }
                label = nil
            } else if label != nil {
                body += line
            }
        }
        return blocks
    }

    /// Minimal DER reader: enough for PKCS#8 / SEC1 envelopes.
    struct Der {
        let tag: UInt8
        let content: Data

        static func parse(_ data: Data) -> (Der, Int)? {
            let b = [UInt8](data)
            guard b.count >= 2 else { return nil }
            var len = Int(b[1])
            var hdr = 2
            if len & 0x80 != 0 {
                let n = len & 0x7F
                guard n >= 1, n <= 4, b.count >= 2 + n else { return nil }
                len = 0
                for i in 0..<n { len = (len << 8) | Int(b[2 + i]) }
                hdr = 2 + n
            }
            guard b.count >= hdr + len else { return nil }
            return (Der(tag: b[0], content: Data(b[hdr..<(hdr + len)])), hdr + len)
        }

        static func children(_ data: Data) -> [Der] {
            var out: [Der] = []
            var rest = data
            while !rest.isEmpty, let (d, used) = parse(rest) {
                out.append(d)
                rest = Data(rest.dropFirst(used))
            }
            return out
        }
    }

    private static let oidRSA = Data([0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x01, 0x01])
    private static let oidEC = Data([0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02, 0x01])

    private static func makePrivateKey(block: PemBlock, cert: SecCertificate) throws -> SecKey {
        switch block.label {
        case "RSA PRIVATE KEY":
            return try rsaKey(pkcs1: block.der)
        case "EC PRIVATE KEY":
            return try ecKey(sec1: block.der, cert: cert)
        case "PRIVATE KEY":
            guard let (outer, _) = Der.parse(block.der), outer.tag == 0x30 else {
                throw PemClientIdentityError.badPem("PKCS#8 key")
            }
            let parts = Der.children(outer.content)
            guard parts.count >= 3, parts[1].tag == 0x30, parts[2].tag == 0x04,
                  let oid = Der.children(parts[1].content).first, oid.tag == 0x06
            else { throw PemClientIdentityError.badPem("PKCS#8 key") }
            if oid.content == oidRSA { return try rsaKey(pkcs1: parts[2].content) }
            if oid.content == oidEC { return try ecKey(sec1: parts[2].content, cert: cert) }
            throw PemClientIdentityError.unsupportedKey("algorithm is neither RSA nor EC")
        default:
            throw PemClientIdentityError.unsupportedKey(block.label)
        }
    }

    private static func rsaKey(pkcs1: Data) throws -> SecKey {
        var err: Unmanaged<CFError>?
        guard let key = SecKeyCreateWithData(pkcs1 as CFData, [
            kSecAttrKeyType: kSecAttrKeyTypeRSA,
            kSecAttrKeyClass: kSecAttrKeyClassPrivate,
        ] as CFDictionary, &err) else {
            throw PemClientIdentityError.unsupportedKey("RSA key rejected (\(err?.takeRetainedValue().localizedDescription ?? "?"))")
        }
        return key
    }

    /// SEC1 `ECPrivateKey` -> SecKey. iOS wants the X9.63 form `04 || X || Y || K`; the public point
    /// comes from the key's optional `[1]` field, or else from the certificate.
    private static func ecKey(sec1: Data, cert: SecCertificate) throws -> SecKey {
        guard let (outer, _) = Der.parse(sec1), outer.tag == 0x30 else { throw PemClientIdentityError.badPem("EC key") }
        let parts = Der.children(outer.content)
        guard parts.count >= 2, parts[1].tag == 0x04 else { throw PemClientIdentityError.badPem("EC key") }
        var priv = parts[1].content
        var pub: Data?
        if let tagged = parts.first(where: { $0.tag == 0xA1 }), let bits = Der.children(tagged.content).first,
           bits.tag == 0x03, bits.content.count > 1
        {
            pub = bits.content.dropFirst()
        }
        if pub == nil, let certKey = SecCertificateCopyKey(cert),
           let ext = SecKeyCopyExternalRepresentation(certKey, nil) as Data?
        {
            pub = ext
        }
        guard let pub, pub.first == 0x04 else { throw PemClientIdentityError.unsupportedKey("EC public point missing") }
        let coord = (pub.count - 1) / 2
        while priv.count > coord, priv.first == 0 { priv = priv.dropFirst() }
        if priv.count < coord { priv = Data(repeating: 0, count: coord - priv.count) + priv }
        var err: Unmanaged<CFError>?
        guard let key = SecKeyCreateWithData((Data(pub) + priv) as CFData, [
            kSecAttrKeyType: kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeyClass: kSecAttrKeyClassPrivate,
        ] as CFDictionary, &err) else {
            throw PemClientIdentityError.unsupportedKey("EC key rejected (\(err?.takeRetainedValue().localizedDescription ?? "?"))")
        }
        return key
    }

    // MARK: - In-memory PKCS#12

    private static let p12Password = "slicepilot"

    static func importedIdentity(certDER: Data, keyBlock: PemBlock) throws -> SecIdentity {
        let pkcs8 = try pkcs8Key(keyBlock, certDER: certDER)
        let p12 = Pkcs12.build(certDER: certDER, pkcs8: pkcs8, password: p12Password)
        var items: CFArray?
        let status = SecPKCS12Import(p12 as CFData, [kSecImportExportPassphrase: p12Password] as CFDictionary, &items)
        guard status == errSecSuccess, let list = items as? [[String: Any]],
              let any = list.first?[kSecImportItemIdentity as String]
        else { throw PemClientIdentityError.keychain("PKCS#12 import", status) }
        return any as! SecIdentity
    }

    /// The key as PKCS#8 `PrivateKeyInfo`; PKCS#1 / SEC1 keys are wrapped with the algorithm identifier
    /// of the certificate's own public key, so key type and curve always match the certificate.
    static func pkcs8Key(_ block: PemBlock, certDER: Data) throws -> Data {
        if block.label == "PRIVATE KEY" { return block.der }
        guard block.label == "RSA PRIVATE KEY" || block.label == "EC PRIVATE KEY" else {
            throw PemClientIdentityError.unsupportedKey(block.label)
        }
        guard let algId = certAlgorithmIdentifier(certDER) else { throw PemClientIdentityError.badPem("certificate public key") }
        return Pkcs12.tlv(0x30, Data([0x02, 0x01, 0x00]) + algId + Pkcs12.tlv(0x04, block.der))
    }

    /// `Certificate.tbsCertificate.subjectPublicKeyInfo.algorithm`, as a full DER element.
    static func certAlgorithmIdentifier(_ certDER: Data) -> Data? {
        guard let (cert, _) = Der.parse(certDER), let tbs = Der.children(cert.content).first else { return nil }
        let fields = Der.children(tbs.content)
        let base = fields.first?.tag == 0xA0 ? 1 : 0 // optional [0] version
        guard fields.count > base + 5 else { return nil }
        let spki = fields[base + 5] // serial, signature, issuer, validity, subject, spki
        guard spki.tag == 0x30, let alg = Der.children(spki.content).first, alg.tag == 0x30 else { return nil }
        return Pkcs12.tlv(alg.tag, alg.content)
    }
}

/// Minimal PKCS#12 (RFC 7292) writer: one pkcs8ShroudedKeyBag (pbeWithSHAAnd3-KeyTripleDES-CBC) and
/// one certBag sharing a `localKeyID`, in unencrypted `data` content, with an HMAC-SHA1 MAC - the
/// classic OpenSSL layout every PKCS#12 reader accepts.
enum Pkcs12 {
    static func tlv(_ tag: UInt8, _ content: Data) -> Data {
        var out = Data([tag])
        let n = content.count
        if n < 0x80 {
            out.append(UInt8(n))
        } else {
            var bytes: [UInt8] = []
            var v = n
            while v > 0 { bytes.insert(UInt8(v & 0xFF), at: 0); v >>= 8 }
            out.append(0x80 | UInt8(bytes.count))
            out.append(contentsOf: bytes)
        }
        out.append(content)
        return out
    }

    static func oid(_ bytes: [UInt8]) -> Data { tlv(0x06, Data(bytes)) }
    static func int(_ v: Int) -> Data {
        var bytes: [UInt8] = []
        var x = v
        repeat { bytes.insert(UInt8(x & 0xFF), at: 0); x >>= 8 } while x > 0
        if bytes[0] & 0x80 != 0 { bytes.insert(0, at: 0) }
        return tlv(0x02, Data(bytes))
    }
    static func seq(_ parts: Data...) -> Data { tlv(0x30, parts.reduce(Data(), +)) }

    static let oidData: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x07, 0x01]
    static let oidShroudedKeyBag: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x0C, 0x0A, 0x01, 0x02]
    static let oidCertBag: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x0C, 0x0A, 0x01, 0x03]
    static let oidX509Cert: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x09, 0x16, 0x01]
    static let oidLocalKeyId: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x09, 0x15]
    static let oidPbeSha3Des: [UInt8] = [0x2A, 0x86, 0x48, 0x86, 0xF7, 0x0D, 0x01, 0x0C, 0x01, 0x03]
    static let oidSha1: [UInt8] = [0x2B, 0x0E, 0x03, 0x02, 0x1A]

    static func random(_ n: Int) -> Data {
        var b = [UInt8](repeating: 0, count: n)
        _ = SecRandomCopyBytes(kSecRandomDefault, n, &b)
        return Data(b)
    }

    static func sha1(_ d: Data) -> Data { Data(Insecure.SHA1.hash(data: d)) }

    /// RFC 7292 appendix B.2 key derivation with SHA-1 (u = 20, v = 64).
    static func kdf(password: String, salt: Data, id: UInt8, iterations: Int, length: Int) -> Data {
        var pw = Data()
        for unit in password.utf16 { pw.append(UInt8(unit >> 8)); pw.append(UInt8(unit & 0xFF)) }
        pw.append(contentsOf: [0, 0])
        let v = 64
        func stretch(_ d: Data) -> Data {
            guard !d.isEmpty else { return Data() }
            let len = v * ((d.count + v - 1) / v)
            return Data((0..<len).map { d[d.startIndex + $0 % d.count] })
        }
        let dBlock = Data(repeating: id, count: v)
        var i = [UInt8](stretch(salt) + stretch(pw))
        var out = Data()
        while out.count < length {
            var a = sha1(dBlock + Data(i))
            for _ in 1..<iterations { a = sha1(a) }
            out.append(a)
            if out.count >= length { break }
            let b = [UInt8](stretch(a).prefix(v))
            for j in stride(from: 0, to: i.count, by: v) {
                var carry = 1
                for k in stride(from: v - 1, through: 0, by: -1) {
                    let sum = Int(i[j + k]) + Int(b[k]) + carry
                    i[j + k] = UInt8(sum & 0xFF)
                    carry = sum >> 8
                }
            }
        }
        return out.prefix(length)
    }

    static func tripleDesCbc(_ plain: Data, key: Data, iv: Data) -> Data {
        var out = [UInt8](repeating: 0, count: plain.count + kCCBlockSize3DES)
        var outLen = 0
        let status = plain.withUnsafeBytes { p in
            key.withUnsafeBytes { k in
                iv.withUnsafeBytes { ivp in
                    CCCrypt(CCOperation(kCCEncrypt), CCAlgorithm(kCCAlgorithm3DES), CCOptions(kCCOptionPKCS7Padding),
                            k.baseAddress, key.count, ivp.baseAddress, p.baseAddress, plain.count, &out, out.count, &outLen)
                }
            }
        }
        return status == kCCSuccess ? Data(out.prefix(outLen)) : Data()
    }

    static func build(certDER: Data, pkcs8: Data, password: String) -> Data {
        let iterations = 2048
        let attrs = tlv(0x31, seq(oid(oidLocalKeyId), tlv(0x31, tlv(0x04, sha1(certDER)))))

        let keySalt = random(8)
        let encKey = kdf(password: password, salt: keySalt, id: 1, iterations: iterations, length: 24)
        let encIv = kdf(password: password, salt: keySalt, id: 2, iterations: iterations, length: 8)
        let encrypted = tripleDesCbc(pkcs8, key: encKey, iv: encIv)
        let epki = seq(seq(oid(oidPbeSha3Des), seq(tlv(0x04, keySalt), int(iterations))), tlv(0x04, encrypted))
        let keyBag = seq(oid(oidShroudedKeyBag), tlv(0xA0, epki), attrs)

        let certBag = seq(oid(oidCertBag), tlv(0xA0, seq(oid(oidX509Cert), tlv(0xA0, tlv(0x04, certDER)))), attrs)

        let safeContents = seq(keyBag, certBag)
        let authSafe = seq(seq(oid(oidData), tlv(0xA0, tlv(0x04, safeContents))))

        let macSalt = random(8)
        let macKey = kdf(password: password, salt: macSalt, id: 3, iterations: iterations, length: 20)
        let mac = Data(HMAC<Insecure.SHA1>.authenticationCode(for: authSafe, using: SymmetricKey(data: macKey)))
        let macData = seq(seq(seq(oid(oidSha1), Data([0x05, 0x00])), tlv(0x04, mac)), tlv(0x04, macSalt), int(iterations))

        return seq(int(3), seq(oid(oidData), tlv(0xA0, tlv(0x04, authSafe))), macData)
    }
}

