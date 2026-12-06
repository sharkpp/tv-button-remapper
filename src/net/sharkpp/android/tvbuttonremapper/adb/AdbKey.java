package net.sharkpp.android.tvbuttonremapper.adb;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * ADB 認証用の RSA 2048 鍵。
 * - AUTH トークンへの署名: adbd は RSA_verify(NID_sha1, token, 20, sig)
 *   で検証する。つまりトークン（20バイト）自体を SHA-1 ダイジェスト
 *   として扱い、署名は DigestInfo(SHA-1, token) に対する PKCS#1 v1.5
 *   署名でなければならない。Java の "SHA1withRSA" は入力をさらに
 *   SHA-1 でハッシュしてしまうため使えない（これが原因で実機 adbd の
 *   署名検証が常に失敗し、接続のたびに許可ダイアログが出ていた）。
 *   正しくは DigestInfo を自分で組み立て "NONEwithRSA" で署名する。
 * - 公開鍵は ADB 仕様の AndroidPubkey blob（524バイト）にして Base64 で送る。
 *   blob = uint32 modulus_size_words(64) | uint32 n0inv |
 *          modulus[256] (little-endian) | rr[256] (little-endian) | uint32 exponent
 * Android 依存なし（JVM単体テスト可能）。Base64 も自前実装（java.util.Base64 は API26+ のため）。
 */
public final class AdbKey {

    public static final int RSA_WORDS = 64;              // 2048bit / 32
    public static final int BLOB_LENGTH = 4 + 4 + 256 + 256 + 4; // 524

    public final PrivateKey privateKey;
    public final RSAPublicKey publicKey;
    public final String comment; // 公開鍵文字列末尾の "user@host" 相当

    private AdbKey(PrivateKey priv, RSAPublicKey pub, String comment) {
        this.privateKey = priv;
        this.publicKey = pub;
        this.comment = comment;
    }

    public static AdbKey generate(String comment) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        return new AdbKey(kp.getPrivate(), (RSAPublicKey) kp.getPublic(), comment);
    }

    /** 永続化したエンコード済み鍵（秘密鍵=PKCS8, 公開鍵=X.509）から復元する。 */
    public static AdbKey fromEncoded(byte[] pkcs8, byte[] x509, String comment) throws Exception {
        KeyFactory kf = KeyFactory.getInstance("RSA");
        PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(x509));
        return new AdbKey(priv, (RSAPublicKey) pub, comment);
    }

    public byte[] privateEncoded() {
        return privateKey.getEncoded(); // PKCS8
    }

    public byte[] publicEncoded() {
        return publicKey.getEncoded(); // X.509 SubjectPublicKeyInfo
    }

    /** SHA-1 の DigestInfo 接頭辞（ダイジェスト長 20 バイト用）。 */
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = {
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02,
            0x1a, 0x05, 0x00, 0x04, 0x14
    };

    /** adbd が期待する署名対象: DigestInfo(SHA-1) + トークン本体。 */
    public static byte[] digestInfo(byte[] token) {
        byte[] out = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, out, 0,
                SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, out, SHA1_DIGEST_INFO_PREFIX.length,
                token.length);
        return out;
    }

    /**
     * AUTH トークン（20バイト）に署名する。adbd はトークンを SHA-1
     * ダイジェストそのものとして RSA_verify するため、DigestInfo を
     * 組み立てて NONEwithRSA（PKCS#1 v1.5 パディングのみ）で署名する。
     */
    public byte[] signToken(byte[] token) throws Exception {
        Signature sig = Signature.getInstance("NONEwithRSA");
        sig.initSign(privateKey);
        sig.update(digestInfo(token));
        return sig.sign();
    }

    /** AndroidPubkey blob（524バイト）を生成する。 */
    public byte[] publicKeyBlob() {
        BigInteger n = publicKey.getModulus();
        BigInteger e = publicKey.getPublicExponent();

        byte[] blob = new byte[BLOB_LENGTH];
        AdbMessage.putIntLE(blob, 0, RSA_WORDS);
        AdbMessage.putIntLE(blob, 4, n0inv(n));
        // modulus: 最下位バイトが先頭に来る little-endian 256バイト
        byte[] nBytes = toFixedBytes(n, 256);
        for (int i = 0; i < 256; i++) {
            blob[8 + i] = nBytes[255 - i];
        }
        // rr = R^2 mod n, R = 2^2048
        BigInteger rr = BigInteger.ONE.shiftLeft(2 * 2048).mod(n);
        byte[] rrBytes = toFixedBytes(rr, 256);
        for (int i = 0; i < 256; i++) {
            blob[8 + 256 + i] = rrBytes[255 - i];
        }
        AdbMessage.putIntLE(blob, 8 + 512, e.intValue());
        return blob;
    }

    /** adbd へ送る公開鍵文字列: "<base64(blob)> <comment>" */
    public String publicKeyString() {
        return base64Encode(publicKeyBlob()) + " " + comment;
    }

    /** n0inv = -n0^{-1} mod 2^32 （n0 は modulus の最下位32bit）。 */
    static int n0inv(BigInteger n) {
        int n0 = n.intValue(); // 最下位32bit
        // Newton法で n0 の逆元を mod 2^32 で求める（n0 は奇数）
        int inv = 1;
        for (int i = 0; i < 5; i++) {
            inv = inv * (2 - n0 * inv);
        }
        return -inv;
    }

    /** BigInteger を符号なし big-endian 固定長バイト列にする。 */
    static byte[] toFixedBytes(BigInteger v, int len) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[len];
        int srcPos = Math.max(0, raw.length - len);
        int count = Math.min(raw.length, len);
        System.arraycopy(raw, srcPos, out, len - count, count);
        return out;
    }

    // ---------- Base64（自前実装、改行なし） ----------

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    public static String base64Encode(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        int i = 0;
        while (i + 3 <= data.length) {
            int v = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8) | (data[i + 2] & 0xff);
            sb.append(B64[(v >> 18) & 63]).append(B64[(v >> 12) & 63])
              .append(B64[(v >> 6) & 63]).append(B64[v & 63]);
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int v = (data[i] & 0xff) << 16;
            sb.append(B64[(v >> 18) & 63]).append(B64[(v >> 12) & 63]).append("==");
        } else if (rem == 2) {
            int v = ((data[i] & 0xff) << 16) | ((data[i + 1] & 0xff) << 8);
            sb.append(B64[(v >> 18) & 63]).append(B64[(v >> 12) & 63])
              .append(B64[(v >> 6) & 63]).append('=');
        }
        return sb.toString();
    }
}
