package br.pucrs.pulsepass.ticket.domain;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Assinatura e verificação HMAC-SHA256 de tokens de QR Code dos ingressos. */
public final class TicketToken {
    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private TicketToken() {}

    public static String sign(UUID ticketId, Instant issuedAt, String secret) {
        Objects.requireNonNull(ticketId, "ticketId");
        Objects.requireNonNull(issuedAt, "issuedAt");
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Segredo de assinatura não pode ser vazio.");
        }
        String encodedId = ENCODER.encodeToString(ticketId.toString().getBytes(StandardCharsets.UTF_8));
        byte[] signature = hmac(ticketId + "|" + issuedAt, secret);
        return encodedId + "." + ENCODER.encodeToString(signature);
    }

    public static UUID parseTicketId(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidTicketTokenException("Token de ingresso ausente.");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            throw new InvalidTicketTokenException("Formato de token inválido.");
        }
        try {
            String decoded = new String(DECODER.decode(parts[0]), StandardCharsets.UTF_8);
            return UUID.fromString(decoded);
        } catch (IllegalArgumentException ex) {
            throw new InvalidTicketTokenException("Identificador de ingresso inválido no token.");
        }
    }

    public static void verify(String token, UUID expectedTicketId, Instant issuedAt, String secret) {
        parseTicketId(token);
        String expected = sign(expectedTicketId, issuedAt, secret);
        if (!MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
            throw new InvalidTicketTokenException("Assinatura do token inválida.");
        }
    }

    private static byte[] hmac(String data, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Falha ao calcular HMAC-SHA256.", ex);
        }
    }
}
