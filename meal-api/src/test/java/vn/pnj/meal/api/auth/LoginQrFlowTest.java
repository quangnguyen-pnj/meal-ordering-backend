package vn.pnj.meal.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import vn.pnj.meal.api.seed.SeedEmployees.Demo;
import vn.pnj.meal.api.support.IntegrationTest;

/** Change request 2026-12-15: sign-in with a login QR issued by this app. */
@DisplayName("login QR")
class LoginQrFlowTest extends IntegrationTest {
  /** Employees of this test only, so other tests' QRs and sessions are not disturbed. */
  private static final String WORKER = "PNJP000070";

  private static final String LEAVER = "PNJP000071";

  @AfterEach
  void restore() {
    jdbc.sql("UPDATE \"Employee\" SET status = 'ACTIVE' WHERE \"employeeCode\" = :c")
        .param("c", LEAVER)
        .update();
  }

  private ResultActions qrLogin(String text) throws Exception {
    return mvc.perform(
        post("/api/auth/qr/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"qrText\":\"%s\"}".formatted(text)));
  }

  private String body(ResultActions actions) throws Exception {
    return actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private String issueOwn(Cookie who) throws Exception {
    String body = body(mvc.perform(post("/api/auth/qr").cookie(who)).andExpect(status().isOk()));
    return JsonPath.read(body, "$.qrText");
  }

  private String auditJson(String action, String entityId) {
    return jdbc.sql(
            """
            SELECT row_to_json(a)::text FROM "AuditLog" a
            WHERE action = :action AND "entityId" = :entityId ORDER BY at DESC, id DESC LIMIT 1
            """)
        .param("action", action)
        .param("entityId", entityId)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  @Test
  @DisplayName("an employee has no QR until they issue one, then sees the same QR again")
  void issueAndShowAgain() throws Exception {
    jdbc.sql(
            "UPDATE \"Employee\" SET \"qrKeyId\" = NULL, \"qrIssuedAt\" = NULL WHERE \"employeeCode\" = :c")
        .param("c", WORKER)
        .update();
    Cookie session = signInReady(WORKER);
    mvc.perform(get("/api/auth/qr").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.qrText").doesNotExist())
        .andExpect(jsonPath("$.issuedAt").doesNotExist());

    String text = issueOwn(session);
    assertThat(text).matches("\\d{42}");
    mvc.perform(get("/api/auth/qr").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.qrText").value(text))
        .andExpect(jsonPath("$.issuedAt").isString());
  }

  @Test
  @DisplayName(
      "CR 2026-12-25: signs in with the employee role only, even an HC admin, and a browser-session cookie")
  void signsInAsEmployeeOnly() throws Exception {
    String text = issueOwn(signInReady(Demo.HC_ADMIN));
    MvcResult res =
        qrLogin(text)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user.employeeCode").value(Demo.HC_ADMIN))
            .andExpect(jsonPath("$.user.roles.length()").value(1))
            .andExpect(jsonPath("$.user.roles[0]").value("EMPLOYEE"))
            .andExpect(jsonPath("$.user.autoSignOut.idleSeconds").value(120))
            .andExpect(jsonPath("$.user.autoSignOut.successSeconds").value(8))
            .andExpect(jsonPath("$.user.signedInWithQr").value(true))
            .andReturn();
    Cookie cookie = res.getResponse().getCookie(SessionService.COOKIE);
    assertThat(cookie).isNotNull();
    assertThat(cookie.isHttpOnly()).isTrue();
    // No Max-Age: the cookie lasts as long as the browser; the server ends the session when idle.
    assertThat(cookie.getMaxAge()).isEqualTo(-1);
    mvc.perform(get("/api/auth/me").cookie(cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user.employeeCode").value(Demo.HC_ADMIN))
        .andExpect(jsonPath("$.user.roles[?(@ == 'HC_ADMIN')]").doesNotExist());
    // Admin screens are closed to a QR session, on any device (product owner, CR 2026-12-25).
    expect(403, cookie, HttpMethod.GET, "/api/employees", null);
    // Their own meals still work.
    expect(200, cookie, HttpMethod.GET, "/api/registrations/me/week", null);
    String method =
        jdbc.sql(
                """
                SELECT method::text FROM "AuthSession"
                WHERE "employeeId" = :id ORDER BY "createdAt" DESC LIMIT 1
                """)
            .param("id", employeeId(Demo.HC_ADMIN))
            .query(String.class)
            .single();
    assertThat(method).isEqualTo("QR");
  }

  @Test
  @DisplayName(
      "CR 2026-12-25: an admin's PIN session keeps their full roles and does not sign out by itself")
  void pinKeepsFullRoles() throws Exception {
    Cookie pin = signInReady(Demo.HC_ADMIN);
    mvc.perform(get("/api/auth/me").cookie(pin))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user.roles[?(@ == 'HC_ADMIN')]").exists())
        .andExpect(jsonPath("$.user.signedInWithQr").value(false))
        .andExpect(jsonPath("$.user.autoSignOut").doesNotExist());
    expect(200, pin, HttpMethod.GET, "/api/employees", null);
  }

  @Test
  @DisplayName(
      "CR 2026-12-25: a PIN session of an employee without an admin role also signs out when idle")
  void employeePinSessionEndsWhenIdle() throws Exception {
    resetEmployee(WORKER, INITIAL_PIN, false);
    Instant start = Instant.parse("2026-12-21T01:00:00Z");
    clock.setFakeTime(start);
    Cookie pin = signIn(WORKER);
    mvc.perform(get("/api/auth/me").cookie(pin))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user.signedInWithQr").value(false))
        .andExpect(jsonPath("$.user.autoSignOut.idleSeconds").value(120))
        .andExpect(jsonPath("$.user.autoSignOut.successSeconds").value(8));
    Duration limit = Duration.ofSeconds(120).plus(SessionService.SHARED_IDLE_GRACE);
    clock.setFakeTime(start.plus(limit).plusSeconds(1));
    mvc.perform(get("/api/auth/me").cookie(pin)).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName(
      "CR 2026-12-25: a QR session ends after session.sharedIdleSeconds plus the grace without a request")
  void sharedSessionEndsWhenIdle() throws Exception {
    Instant start = Instant.parse("2026-12-21T01:00:00Z");
    clock.setFakeTime(start);
    Cookie cookie = qrCookie(issueOwn(signInReady(WORKER)));
    Duration limit = Duration.ofSeconds(120).plus(SessionService.SHARED_IDLE_GRACE);

    clock.setFakeTime(start.plus(limit).minusSeconds(1));
    mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk());
    clock.setFakeTime(start.plus(limit).minusSeconds(1).plus(limit).plusSeconds(1));
    mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
  }

  @Test
  @DisplayName(
      "CR 2026-12-25: every request, POST /auth/activity included, keeps a QR session alive")
  void activityKeepsAlive() throws Exception {
    Instant start = Instant.parse("2026-12-21T01:00:00Z");
    clock.setFakeTime(start);
    Cookie cookie = qrCookie(issueOwn(signInReady(WORKER)));
    // Ten minutes of use, one heartbeat every 30 seconds: still signed in.
    for (int i = 1; i <= 20; i++) {
      clock.setFakeTime(start.plusSeconds(30L * i));
      mvc.perform(post("/api/auth/activity").cookie(cookie)).andExpect(status().isNoContent());
    }
    mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk());
  }

  @Test
  @DisplayName("CR 2026-12-25: the idle limit follows the factory's setting, 30 to 3600 seconds")
  void idleFollowsSetting() throws Exception {
    Cookie hc = signInReady(Demo.HC_ADMIN);
    String url = "/api/admin/settings/session.sharedIdleSeconds";
    expect(400, hc, HttpMethod.PUT, url, "{'value':10}");
    expect(400, hc, HttpMethod.PUT, url, "{'value':4000}");
    expect(
        400, hc, HttpMethod.PUT, "/api/admin/settings/session.sharedSuccessSeconds", "{'value':0}");
    expect(200, hc, HttpMethod.PUT, url, "{'value':300}");
    try {
      Instant start = Instant.parse("2026-12-21T01:00:00Z");
      clock.setFakeTime(start);
      Cookie cookie = qrCookie(issueOwn(signInReady(WORKER)));
      mvc.perform(get("/api/auth/me").cookie(cookie))
          .andExpect(jsonPath("$.user.autoSignOut.idleSeconds").value(300));
      clock.setFakeTime(start.plusSeconds(300 + 59));
      mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isOk());
    } finally {
      clock.clearFakeTime();
      expect(200, signInReady(Demo.HC_ADMIN), HttpMethod.PUT, url, "{'value':120}");
    }
  }

  private Cookie qrCookie(String text) throws Exception {
    Cookie cookie =
        qrLogin(text)
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie(SessionService.COOKIE);
    assertThat(cookie).isNotNull();
    return cookie;
  }

  @Test
  @DisplayName("is not held up by a pending forced PIN change, like SSO")
  void noForcedPinChange() throws Exception {
    String text = issueOwn(signInReady(WORKER));
    resetEmployee(WORKER); // temporary PIN again
    qrLogin(text)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user.pinMustChange").value(false));
  }

  @Test
  @DisplayName("reissuing revokes the previous QR")
  void reissueRevokes() throws Exception {
    Cookie session = signInReady(WORKER);
    String first = issueOwn(session);
    String second = issueOwn(session);
    assertThat(second).isNotEqualTo(first);
    qrLogin(first)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("QR_INVALID"));
    qrLogin(second).andExpect(status().isOk());
  }

  @Test
  @DisplayName("rejects a changed digit, an employee code and junk with the same answer")
  void rejectsForgeries() throws Exception {
    String text = issueOwn(signInReady(WORKER));
    char last = text.charAt(text.length() - 1);
    String tampered = text.substring(0, 41) + (last == '9' ? '0' : (char) (last + 1));
    String unknownKey = (text.charAt(0) == '9' ? "0" : "9") + text.substring(1);
    for (String bad : new String[] {tampered, unknownKey, WORKER, "0".repeat(42), "x"}) {
      qrLogin(bad)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.code").value("QR_INVALID"));
    }
  }

  @Test
  @DisplayName("stops working once the employee has left, and cannot be reissued for them")
  void refusedAfterLeaving() throws Exception {
    String text = issueOwn(signInReady(LEAVER));
    jdbc.sql("UPDATE \"Employee\" SET status = 'LEFT' WHERE \"employeeCode\" = :c")
        .param("c", LEAVER)
        .update();
    qrLogin(text)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("QR_INVALID"));
    Cookie hc = signInReady(Demo.HC_ADMIN);
    String answer = expect(409, hc, HttpMethod.POST, "/api/employees/" + LEAVER + "/qr", "{}");
    assertThat(answer).contains("INVALID_STATE");
  }

  @Test
  @DisplayName("audits issues and admin views without the QR text or its key id")
  void audited() throws Exception {
    Cookie hc = signInReady(Demo.HC_ADMIN);
    String issued =
        JsonPath.read(
            expect(
                200,
                hc,
                HttpMethod.POST,
                "/api/employees/" + WORKER + "/qr",
                "{'reason':'Mất thẻ'}"),
            "$.qrText");
    String id = employeeId(WORKER);
    String issueEntry = auditJson("employee.qr.issued", id);
    assertThat(issueEntry).contains("\"reason\":\"Mất thẻ\"").doesNotContain(issued);
    assertThat(issueEntry).doesNotContain(issued.substring(0, LoginQrCodec.KEY_ID_DIGITS));

    String shown = JsonPath.read(read(hc, "/api/employees/" + WORKER + "/qr"), "$.qrText");
    assertThat(shown).isEqualTo(issued);
    assertThat(auditJson("employee.qr.viewed", id)).isNotNull().doesNotContain(issued);

    issueOwn(signInReady(WORKER));
    assertThat(auditJson("auth.qr.issued", id)).isNotNull();
  }

  @Test
  @DisplayName("keeps no usable QR in the database: only the key id, never the signature")
  void nothingUsableStored() throws Exception {
    String text = issueOwn(signInReady(WORKER));
    String row =
        jdbc.sql("SELECT row_to_json(e)::text FROM \"Employee\" e WHERE \"employeeCode\" = :c")
            .param("c", WORKER)
            .query(String.class)
            .single();
    assertThat(row).doesNotContain(text).doesNotContain(text.substring(LoginQrCodec.KEY_ID_DIGITS));
  }

  @Test
  @DisplayName("needs a session to see or issue one's own QR")
  void ownNeedsSession() throws Exception {
    mvc.perform(get("/api/auth/qr")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/auth/qr")).andExpect(status().isUnauthorized());
  }
}
