package vn.pnj.meal.api.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.pnj.meal.api.clock.ClockService;
import vn.pnj.meal.api.config.AppProperties;
import vn.pnj.meal.api.db.AuthSession;
import vn.pnj.meal.api.db.AuthSessionRepository;
import vn.pnj.meal.api.db.Enums.AuthMethod;
import vn.pnj.meal.api.db.Ids;
import vn.pnj.meal.api.settings.SettingKey;
import vn.pnj.meal.api.settings.SettingsService;

/**
 * Postgres-backed sessions behind an httpOnly cookie: 32 random bytes in the cookie, only their
 * SHA-256 in the database. Expiry is judged by {@link ClockService}, so fake time ages sessions.
 *
 * <p>CR 2026-12-25: a session of the units' shared tablets and laptops ends when idle: every QR
 * session, and a PIN or SSO session of an employee who holds no admin role (product owner,
 * 2026-12-25; admins keep the fixed lifetime). It ends after {@code session.sharedIdleSeconds}
 * without a request, plus {@link #SHARED_IDLE_GRACE}; every request moves its end later. The web
 * signs out itself at exactly the idle time and calls {@code POST /auth/activity} while someone is
 * using the screen, so the grace only covers that heartbeat's spacing. The server limit is the
 * safety net for a tablet whose page was closed or crashed.
 */
@Service
public class SessionService {
  public static final String COOKIE = "meal_session";

  /** Room for the web's heartbeat spacing (30 s) and {@link #EXTEND_STEP}. */
  public static final Duration SHARED_IDLE_GRACE = Duration.ofSeconds(60);

  /** A shared session's end is only written when it moves by at least this much. */
  static final Duration EXTEND_STEP = Duration.ofSeconds(15);

  private static final SecureRandom RANDOM = new SecureRandom();

  private final AuthSessionRepository sessions;
  private final ClockService clock;
  private final AppProperties properties;
  private final SettingsService settings;
  private final JdbcClient jdbc;

  public SessionService(
      AuthSessionRepository sessions,
      ClockService clock,
      AppProperties properties,
      SettingsService settings,
      JdbcClient jdbc) {
    this.sessions = sessions;
    this.clock = clock;
    this.properties = properties;
    this.settings = settings;
    this.jdbc = jdbc;
  }

  /**
   * @param idleSeconds set for an idle-limited session (QR, or an employee without an admin role),
   *     whose cookie then lasts as long as the browser: the server ends it when idle
   */
  public record Created(String id, String token, Instant expiresAt, Integer idleSeconds) {}

  /**
   * @param idleLimited the session ends when idle; the web then signs out by itself too
   */
  public record Active(String id, String employeeId, AuthMethod method, boolean idleLimited) {}

  public boolean secureCookies() {
    return properties.cookieSecure();
  }

  public static String hashToken(String token) {
    try {
      MessageDigest sha = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(sha.digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Transactional
  public Created create(String employeeId, AuthMethod method, String userAgent) {
    Instant now = clock.now();
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    Integer idleSeconds =
        method == AuthMethod.QR || holdsNoAdminRole(employeeId)
            ? sharedIdleSeconds(employeeId)
            : null;
    Instant expiresAt =
        idleSeconds == null
            ? now.plusMillis(Math.round(properties.sessionTtlHours() * 3_600_000))
            : sharedEnd(now, idleSeconds);
    // Housekeeping: expired sessions are not business data.
    sessions.deleteExpired(now);
    String id = Ids.newId(now.toEpochMilli());
    String agent =
        userAgent == null ? null : userAgent.substring(0, Math.min(255, userAgent.length()));
    sessions.save(
        new AuthSession(id, employeeId, hashToken(token), method, expiresAt, agent, idleSeconds));
    return new Created(id, token, expiresAt, idleSeconds);
  }

  /** The session behind a cookie, if still valid; a shared session's end moves later (idle). */
  @Transactional
  public Optional<Active> findActive(String token) {
    Instant now = clock.now();
    return sessions
        .findByTokenHash(hashToken(token))
        .filter(s -> s.getExpiresAt().isAfter(now))
        .map(
            s -> {
              if (s.getIdleSeconds() != null) {
                Instant end = sharedEnd(now, s.getIdleSeconds());
                if (!end.isBefore(s.getExpiresAt().plus(EXTEND_STEP))) {
                  sessions.extend(s.getId(), end);
                }
              }
              return new Active(
                  s.getId(), s.getEmployeeId(), s.getMethod(), s.getIdleSeconds() != null);
            });
  }

  private static Instant sharedEnd(Instant now, int idleSeconds) {
    return now.plusSeconds(idleSeconds).plus(SHARED_IDLE_GRACE);
  }

  /** True when the employee holds no active admin role assignment (CR 2026-12-25). */
  private boolean holdsNoAdminRole(String employeeId) {
    Long active =
        jdbc.sql(
                """
                SELECT count(*) FROM "RoleAssignment"
                WHERE "employeeId" = :id AND "revokedAt" IS NULL
                """)
            .param("id", employeeId)
            .query(Long.class)
            .single();
    return active == 0;
  }

  /** The idle limit of the employee's factory (CR 2026-12-25). */
  private int sharedIdleSeconds(String employeeId) {
    String factoryId =
        jdbc.sql(
                """
                SELECT o."factoryId" FROM "Employee" e
                JOIN "OrgUnit" o ON o.id = e."orgUnitId"
                WHERE e.id = :id
                """)
            .param("id", employeeId)
            .query(String.class)
            .single();
    return settings.getInt(factoryId, SettingKey.SESSION_SHARED_IDLE_SECONDS);
  }

  @Transactional
  public void revoke(String sessionId) {
    sessions.deleteById(sessionId);
  }

  /** Signs the employee out everywhere, except {@code keepSessionId} when given. */
  @Transactional
  public void revokeAllForEmployee(String employeeId, String keepSessionId) {
    if (keepSessionId == null) {
      sessions.deleteByEmployee(employeeId);
    } else {
      sessions.deleteByEmployeeExcept(employeeId, keepSessionId);
    }
  }

  public void setCookie(HttpHeaders headers, Created session) {
    ResponseCookie.ResponseCookieBuilder cookie = cookie(session.token());
    if (session.idleSeconds() == null) {
      long seconds = Math.max(0, Duration.between(clock.now(), session.expiresAt()).toSeconds());
      cookie.maxAge(seconds);
    }
    headers.add(HttpHeaders.SET_COOKIE, cookie.build().toString());
  }

  public void clearCookie(HttpHeaders headers) {
    headers.add(HttpHeaders.SET_COOKIE, cookie("").maxAge(0).build().toString());
  }

  private ResponseCookie.ResponseCookieBuilder cookie(String value) {
    return ResponseCookie.from(COOKIE, value)
        .httpOnly(true)
        .sameSite("Lax")
        .secure(properties.cookieSecure())
        .path("/");
  }
}
