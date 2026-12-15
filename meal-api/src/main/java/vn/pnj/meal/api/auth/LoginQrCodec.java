package vn.pnj.meal.api.auth;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The text inside a login QR (CR 2026-12-15): 42 decimal digits, the 12-digit {@code qrKeyId}
 * followed by 30 digits of HMAC-SHA256(key, keyId and employee id), about 100 bits.
 *
 * <p>Digits only, on purpose: USB scanners "type" the QR like a keyboard, and Vietnamese input
 * methods (Telex, VNI) rewrite letters and the digits that follow vowels; a run of digits survives
 * any keyboard layout. The length tells a QR apart from an employee code (at most 32 characters).
 */
public final class LoginQrCodec {
  public static final int KEY_ID_DIGITS = 12;
  public static final int MAC_DIGITS = 30;
  public static final int LENGTH = KEY_ID_DIGITS + MAC_DIGITS;
  private static final Pattern FORMAT = Pattern.compile("\\d{" + LENGTH + "}");
  private static final BigInteger MAC_MODULUS = BigInteger.TEN.pow(MAC_DIGITS);
  private static final BigInteger KEY_ID_MODULUS = BigInteger.TEN.pow(KEY_ID_DIGITS);
  private static final SecureRandom RANDOM = new SecureRandom();

  private final SecretKeySpec key;

  public LoginQrCodec(String secret) {
    if (secret == null || secret.isEmpty()) {
      throw new IllegalArgumentException("A login QR key is required");
    }
    this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
  }

  /** The two halves of a QR text that has the right shape; nothing is verified yet. */
  public record Parsed(String keyId, String mac) {}

  /** A fresh random key id: 12 digits, leading zeros kept. */
  public static String newKeyId() {
    return pad(new BigInteger(64, RANDOM).mod(KEY_ID_MODULUS), KEY_ID_DIGITS);
  }

  /** The QR text for this key id and employee. */
  public String encode(String keyId, String employeeId) {
    return keyId + mac(keyId, employeeId);
  }

  /** Empty unless the text is exactly 42 digits (surrounding blanks from a scanner are dropped). */
  public static Optional<Parsed> parse(String text) {
    if (text == null) {
      return Optional.empty();
    }
    String trimmed = text.strip();
    if (!FORMAT.matcher(trimmed).matches()) {
      return Optional.empty();
    }
    return Optional.of(
        new Parsed(trimmed.substring(0, KEY_ID_DIGITS), trimmed.substring(KEY_ID_DIGITS)));
  }

  /** Constant-time check that {@code parsed} was made for this employee with this key. */
  public boolean verify(Parsed parsed, String employeeId) {
    byte[] expected = mac(parsed.keyId(), employeeId).getBytes(StandardCharsets.US_ASCII);
    byte[] actual = parsed.mac().getBytes(StandardCharsets.US_ASCII);
    return MessageDigest.isEqual(expected, actual);
  }

  private String mac(String keyId, String employeeId) {
    try {
      Mac hmac = Mac.getInstance("HmacSHA256");
      hmac.init(key);
      byte[] digest =
          hmac.doFinal(
              ("meal-login-qr|v1|" + keyId + "|" + employeeId).getBytes(StandardCharsets.UTF_8));
      // 128 bits reduced modulo 10^30: the bias is below 2^-28, far under what matters here.
      BigInteger value = new BigInteger(1, Arrays.copyOf(digest, 16));
      return pad(value.mod(MAC_MODULUS), MAC_DIGITS);
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String pad(BigInteger value, int digits) {
    String text = value.toString();
    return "0".repeat(digits - text.length()) + text;
  }
}
