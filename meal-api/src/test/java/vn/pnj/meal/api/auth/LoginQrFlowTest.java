package vn.pnj.meal.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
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
  @DisplayName("signs in with the person's full roles and an httpOnly session cookie")
  void signsInWithFullRoles() throws Exception {
    String text = issueOwn(signInReady(Demo.HC_ADMIN));
    MvcResult res =
        qrLogin(text)
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user.employeeCode").value(Demo.HC_ADMIN))
            .andExpect(jsonPath("$.user.roles[?(@ == 'HC_ADMIN')]").exists())
            .andReturn();
    Cookie cookie = res.getResponse().getCookie(SessionService.COOKIE);
    assertThat(cookie).isNotNull();
    assertThat(cookie.isHttpOnly()).isTrue();
    mvc.perform(get("/api/auth/me").cookie(cookie))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user.employeeCode").value(Demo.HC_ADMIN));
    // An admin screen works in a QR session (full roles, product owner 2026-12-15).
    expect(200, cookie, HttpMethod.GET, "/api/employees", null);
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
