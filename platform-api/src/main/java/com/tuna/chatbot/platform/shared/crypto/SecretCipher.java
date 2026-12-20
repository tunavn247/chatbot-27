package com.tuna.chatbot.platform.shared.crypto;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM cho secret của nhà cung cấp, có keyring để xoay khoá (CF-42).
 *
 * <ul>
 *   <li>Ghi: luôn bằng khoá đang dùng, định dạng {@code v2:<kid>:base64(nonce[12] | ciphertext+tag)}; {@code kid} (8
 *       hex) suy ra từ khoá và được ràng buộc vào ciphertext qua AAD.
 *   <li>Đọc: {@code v2} tra khoá theo {@code kid}; {@code v1:base64(...)} (trước CF-42, không có kid) thử lần lượt
 *       mọi khoá — thẻ GCM cho biết khoá đúng.
 *   <li>{@link #needsRotation} cho biết giá trị cần mã hoá lại bằng khoá đang dùng.
 * </ul>
 */
@Component
public class SecretCipher {

    private static final String V1 = "v1:";
    private static final String V2 = "v2:";
    private static final int KID_CHARS = 8;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String activeKid;
    /** kid → khoá; phần tử đầu là khoá đang dùng. */
    private final Map<String, SecretKeySpec> keys;

    private final SecureRandom random = new SecureRandom();

    @Autowired
    public SecretCipher(AppProperties properties) {
        this(properties.encryptionKey(), properties.encryptionPreviousKeys());
    }

    public SecretCipher(String base64Key) {
        this(base64Key, List.of());
    }

    public SecretCipher(String activeBase64Key, List<String> previousBase64Keys) {
        Map<String, SecretKeySpec> ring = new LinkedHashMap<>();
        List<String> all = new ArrayList<>();
        all.add(activeBase64Key);
        all.addAll(previousBase64Keys == null ? List.of() : previousBase64Keys);
        for (String encoded : all) {
            if (encoded == null || encoded.isBlank()) {
                continue;
            }
            SecretKeySpec key = parseKey(encoded.strip());
            String kid = keyId(key);
            SecretKeySpec existing = ring.putIfAbsent(kid, key);
            if (existing != null && !MessageDigest.isEqual(existing.getEncoded(), key.getEncoded())) {
                throw new IllegalStateException("Hai khoá mã hoá trùng kid " + kid + " — sinh khoá mới");
            }
        }
        if (ring.isEmpty()) {
            throw new IllegalStateException("Thiếu PLATFORM_ENCRYPTION_KEY");
        }
        this.keys = Map.copyOf(ring);
        this.activeKid = ring.keySet().iterator().next();
    }

    /** kid của khoá đang dùng — giá trị mã hoá bằng khoá này có tiền tố {@code v2:<kid>:}. */
    public String activeKeyId() {
        return activeKid;
    }

    /** Giá trị có phải secret đã mã hoá (bất kỳ phiên bản nào) hay không. */
    public static boolean isEncrypted(String stored) {
        return stored != null && (stored.startsWith(V1) || stored.startsWith(V2));
    }

    /** {@code true} nếu là secret mã hoá nhưng không phải bằng khoá đang dùng (v1, hoặc v2 với kid khác). */
    public boolean needsRotation(String stored) {
        return isEncrypted(stored) && !stored.startsWith(V2 + activeKid + ":");
    }

    public String encrypt(String plaintext) {
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKid), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(activeKid));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = ByteBuffer.allocate(nonce.length + encrypted.length)
                    .put(nonce)
                    .put(encrypted)
                    .array();
            return V2 + activeKid + ":" + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không mã hoá được secret", e);
        }
    }

    public String decrypt(String stored) {
        if (stored != null && stored.startsWith(V2)) {
            return decryptV2(stored);
        }
        if (stored != null && stored.startsWith(V1)) {
            return decryptV1(stored);
        }
        throw new IllegalArgumentException("Định dạng secret không hợp lệ");
    }

    private String decryptV2(String stored) {
        int sep = stored.indexOf(':', V2.length());
        if (sep < 0) {
            throw new IllegalArgumentException("Định dạng secret không hợp lệ");
        }
        String kid = stored.substring(V2.length(), sep);
        SecretKeySpec key = keys.get(kid);
        if (key == null) {
            throw new IllegalStateException(
                    "Không có khoá kid=" + kid + " — thêm khoá cũ vào PLATFORM_ENCRYPTION_PREVIOUS_KEYS");
        }
        try {
            return open(key, aad(kid), decode(stored.substring(sep + 1)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Không giải mã được secret (dữ liệu bị sửa)", e);
        }
    }

    private String decryptV1(String stored) {
        byte[] payload = decode(stored.substring(V1.length()));
        for (SecretKeySpec key : orderedKeys()) {
            try {
                return open(key, null, payload);
            } catch (GeneralSecurityException wrongKey) {
                // thử khoá kế tiếp — thẻ GCM sai nghĩa là không phải khoá này (hoặc dữ liệu bị sửa)
            }
        }
        throw new IllegalStateException("Không giải mã được secret v1 bằng khoá nào (sai khoá hoặc dữ liệu bị sửa)");
    }

    private List<SecretKeySpec> orderedKeys() {
        List<SecretKeySpec> ordered = new ArrayList<>();
        ordered.add(keys.get(activeKid));
        keys.forEach((kid, key) -> {
            if (!kid.equals(activeKid)) {
                ordered.add(key);
            }
        });
        return ordered;
    }

    private static String open(SecretKeySpec key, byte[] aad, byte[] payload) throws GeneralSecurityException {
        if (payload.length <= NONCE_BYTES) {
            throw new IllegalArgumentException("Định dạng secret không hợp lệ");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, payload, 0, NONCE_BYTES));
        if (aad != null) {
            cipher.updateAAD(aad);
        }
        byte[] plain = cipher.doFinal(payload, NONCE_BYTES, payload.length - NONCE_BYTES);
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static byte[] decode(String base64) {
        try {
            return Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Định dạng secret không hợp lệ", e);
        }
    }

    private static byte[] aad(String kid) {
        return (V2 + kid).getBytes(StandardCharsets.US_ASCII);
    }

    private static SecretKeySpec parseKey(String base64Key) {
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Khoá mã hoá phải là base64 của 32 byte", e);
        }
        if (raw.length != 32) {
            throw new IllegalStateException("Khoá mã hoá phải là 32 byte (base64), hiện là " + raw.length);
        }
        return new SecretKeySpec(raw, "AES");
    }

    /** Định danh công khai của khoá: 8 hex đầu của SHA-256(nhãn ‖ khoá) — không lộ thông tin dùng được về khoá. */
    private static String keyId(SecretKeySpec key) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update("tuna-chatbot/secret-kid/v1".getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(sha.digest(key.getEncoded())).substring(0, KID_CHARS);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Gợi ý hiển thị an toàn: {@code sk-…abcd}. */
    public static String hint(String secret) {
        if (secret == null || secret.isBlank()) {
            return null;
        }
        if (secret.length() <= 8) {
            return "••••";
        }
        return secret.substring(0, 3) + "…" + secret.substring(secret.length() - 4);
    }
}
