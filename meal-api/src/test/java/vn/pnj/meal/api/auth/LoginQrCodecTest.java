package vn.pnj.meal.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("login QR text (CR 2026-12-15)")
class LoginQrCodecTest {
  private static final String KEY = "a-test-key-a-test-key-a-test-key-0123";
  private final LoginQrCodec codec = new LoginQrCodec(KEY);

  @Test
  @DisplayName("is 42 digits that start with the key id and verify for their employee")
  void roundTrip() {
    String keyId = LoginQrCodec.newKeyId();
    String text = codec.encode(keyId, "emp_1");
    assertThat(text).matches("\\d{42}").startsWith(keyId);
    LoginQrCodec.Parsed parsed = LoginQrCodec.parse(text).orElseThrow();
    assertThat(parsed.keyId()).isEqualTo(keyId);
    assertThat(codec.verify(parsed, "emp_1")).isTrue();
  }

  @Test
  @DisplayName("is the same every time, so the app can show it again")
  void stable() {
    assertThat(codec.encode("000000000042", "emp_1"))
        .isEqualTo(codec.encode("000000000042", "emp_1"));
  }

  @Test
  @DisplayName("does not verify for another employee, another key or a changed digit")
  void rejectsForgeries() {
    String text = codec.encode("123456789012", "emp_1");
    LoginQrCodec.Parsed parsed = LoginQrCodec.parse(text).orElseThrow();
    assertThat(codec.verify(parsed, "emp_2")).isFalse();
    assertThat(new LoginQrCodec(KEY + "x").verify(parsed, "emp_1")).isFalse();
    char last = text.charAt(text.length() - 1);
    String tampered =
        text.substring(0, text.length() - 1) + (last == '9' ? '0' : (char) (last + 1));
    assertThat(codec.verify(LoginQrCodec.parse(tampered).orElseThrow(), "emp_1")).isFalse();
    // Another key id with the same signature part (a QR copied onto someone else's id).
    String moved = "123456789013" + text.substring(LoginQrCodec.KEY_ID_DIGITS);
    assertThat(codec.verify(LoginQrCodec.parse(moved).orElseThrow(), "emp_1")).isFalse();
  }

  @ParameterizedTest(name = "rejects \"{0}\"")
  @ValueSource(
      strings = {
        "",
        "PNJP000001",
        "12345678901234567890123456789012345678901",
        "1234567890123456789012345678901234567890123",
        "12345678901234567890123456789012345678901a",
        "https://example.test/123456789012345678901234567890123456789012"
      })
  void rejectsOtherShapes(String text) {
    assertThat(LoginQrCodec.parse(text)).isEmpty();
  }

  @Test
  @DisplayName("ignores the blanks or line break a USB scanner adds")
  void trimsScannerSuffix() {
    String text = codec.encode("000000000001", "emp_1");
    assertThat(LoginQrCodec.parse(" " + text + "\r\n")).isPresent();
  }

  @Test
  @DisplayName("draws 12-digit key ids that do not repeat in practice")
  void keyIds() {
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < 1000; i++) {
      String id = LoginQrCodec.newKeyId();
      assertThat(id).matches("\\d{12}");
      seen.add(id);
    }
    assertThat(seen).hasSize(1000);
  }
}
