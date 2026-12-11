import CryptoKit
import Foundation
import Shared

/// CryptoKit behind the shared Connect crypto; install with `ConnectCryptoPrimitives.shared.bridge`.
final class CryptoKitConnectBridge: ConnectCryptoBridge {
    func p256NewPrivateKey() -> Data {
        return P256.KeyAgreement.PrivateKey().rawRepresentation
    }

    func p256PublicKey(privateKey: Data) -> Data? {
        return (try? P256.KeyAgreement.PrivateKey(rawRepresentation: privateKey))?.publicKey.derRepresentation
    }

    func p256Agree(privateKey: Data, peerPublicKey: Data) -> Data? {
        guard let own: P256.KeyAgreement.PrivateKey = try? P256.KeyAgreement.PrivateKey(rawRepresentation: privateKey),
              let peer: P256.KeyAgreement.PublicKey = try? P256.KeyAgreement.PublicKey(derRepresentation: peerPublicKey),
              let secret: SharedSecret = try? own.sharedSecretFromKeyAgreement(with: peer)
        else {
            return nil
        }
        return secret.withUnsafeBytes { Data($0) }
    }

    func aesGcmSeal(key: Data, iv: Data, plaintext: Data) -> Data? {
        guard let nonce: AES.GCM.Nonce = try? AES.GCM.Nonce(data: iv),
              let box: AES.GCM.SealedBox = try? AES.GCM.seal(plaintext, using: SymmetricKey(data: key), nonce: nonce)
        else {
            return nil
        }
        return box.ciphertext + box.tag
    }

    func aesGcmOpen(key: Data, iv: Data, sealed: Data) -> Data? {
        guard sealed.count >= 16,
              let nonce: AES.GCM.Nonce = try? AES.GCM.Nonce(data: iv),
              let box: AES.GCM.SealedBox = try? AES.GCM.SealedBox(
                  nonce: nonce,
                  ciphertext: sealed.dropLast(16),
                  tag: sealed.suffix(16)
              )
        else {
            return nil
        }
        return try? AES.GCM.open(box, using: SymmetricKey(data: key))
    }
}
