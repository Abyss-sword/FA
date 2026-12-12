package application.cloud.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** 云端 KeyEnvelope（不透明密文；客户端不解包服务端返回结构）。 */
public record CloudKeyEnvelope(String envelopeId, String envelopeType, int keyVersion,
                               String kdf, int kdfIterations, String kdfSalt, String cipher,
                               String ciphertext, String nonce, String aad, String label,
                               String createdAt, String revokedAt) {

    public static CloudKeyEnvelope from(Map<String, Object> json) {
        return new CloudKeyEnvelope(
                text(json, "envelopeId"), text(json, "envelopeType"),
                (int) JsonValues.number(json, 1, "keyVersion"), text(json, "kdf"),
                (int) JsonValues.number(json, 210000, "kdfIterations"),
                text(json, "kdfSalt"), text(json, "cipher"), text(json, "ciphertext"),
                text(json, "nonce"), text(json, "aad"), text(json, "label"),
                text(json, "createdAt"), text(json, "revokedAt"));
    }

    /** 创建请求体（不含 id/createdAt/revokedAt）。 */
    public Map<String, Object> createRequestJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        if (envelopeId != null && !envelopeId.isBlank()) {
            json.put("envelopeId", envelopeId);
        }
        json.put("envelopeType", envelopeType);
        json.put("keyVersion", keyVersion);
        json.put("kdf", kdf);
        json.put("kdfIterations", kdfIterations);
        json.put("kdfSalt", kdfSalt);
        json.put("cipher", cipher);
        json.put("ciphertext", ciphertext);
        json.put("nonce", nonce);
        json.put("aad", aad);
        json.put("label", label);
        return json;
    }

    private static String text(Map<String, Object> json, String key) {
        String value = JsonValues.text(json, key);
        return value == null ? "" : value;
    }
}

