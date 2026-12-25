package vn.pnj.meal.api.settings;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Port of the "settings (plan 6.4)" part of packages/shared/src/rules/misc.test.ts. */
@DisplayName("settings (plan 6.4)")
class SettingKeyTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("every default validates against its own shape")
  void defaultsValid() {
    for (SettingKey key : SettingKey.values()) {
      assertThat(key.accepts(JSON.readTree(key.defaultJson()))).as(key.code()).isTrue();
    }
  }

  @Test
  @DisplayName("BR-03: registration.close defaults to Thursday 23:59")
  void closeDefault() {
    assertThat(JSON.readTree(SettingKey.REGISTRATION_CLOSE.defaultJson()))
        .isEqualTo(JSON.readTree("{\"weekday\":4,\"time\":\"23:59\"}"));
  }

  @Test
  @DisplayName(
      "holds the 17 keys of plan 6.4, close.autoFinalizeAt (BR-43) and the two shared-session keys (CR 2026-12-25)")
  void keys() {
    assertThat(SettingKey.values()).hasSize(20);
    assertThat(SettingKey.fromCode("pin.maxAttempts")).isEqualTo(SettingKey.PIN_MAX_ATTEMPTS);
    assertThat(SettingKey.fromCode("nope")).isNull();
  }

  @Test
  @DisplayName("rejects malformed values")
  void malformed() {
    assertThat(SettingKey.DAY_LOCK_TIME.accepts(JSON.readTree("\"8:00\""))).isFalse();
    assertThat(SettingKey.DELIVERY_TOLERANCE_PCT.accepts(JSON.readTree("150"))).isFalse();
    assertThat(SettingKey.PIN_MAX_ATTEMPTS.accepts(JSON.readTree("0"))).isFalse();
    assertThat(SettingKey.SERVING_DAYS.accepts(JSON.readTree("[]"))).isFalse();
    assertThat(SettingKey.SERVING_DAYS.accepts(JSON.readTree("[1,8]"))).isFalse();
    assertThat(SettingKey.REGISTRATION_CLOSE.accepts(JSON.readTree("{\"weekday\":4}"))).isFalse();
  }

  @Test
  @DisplayName("CR 2026-12-25: shared-session seconds stay within their bounds")
  void sharedSessionBounds() {
    SettingKey idle = SettingKey.SESSION_SHARED_IDLE_SECONDS;
    SettingKey success = SettingKey.SESSION_SHARED_SUCCESS_SECONDS;
    assertThat(JSON.readTree(idle.defaultJson()).asInt()).isEqualTo(120);
    assertThat(JSON.readTree(success.defaultJson()).asInt()).isEqualTo(8);
    assertThat(idle.accepts(JSON.readTree("30"))).isTrue();
    assertThat(idle.accepts(JSON.readTree("3600"))).isTrue();
    assertThat(idle.accepts(JSON.readTree("29"))).isFalse();
    assertThat(idle.accepts(JSON.readTree("3601"))).isFalse();
    assertThat(idle.accepts(JSON.readTree("120.5"))).isFalse();
    assertThat(success.accepts(JSON.readTree("3"))).isTrue();
    assertThat(success.accepts(JSON.readTree("61"))).isFalse();
  }
}
