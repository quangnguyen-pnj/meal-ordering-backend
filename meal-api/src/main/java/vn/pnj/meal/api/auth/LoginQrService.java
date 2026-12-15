package vn.pnj.meal.api.auth;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.pnj.meal.api.audit.AuditService;
import vn.pnj.meal.api.clock.ClockService;
import vn.pnj.meal.api.common.ApiErrorCode;
import vn.pnj.meal.api.common.ApiException;
import vn.pnj.meal.api.common.Times;
import vn.pnj.meal.api.config.AppProperties;
import vn.pnj.meal.api.db.Employee;
import vn.pnj.meal.api.db.EmployeeRepository;
import vn.pnj.meal.api.db.Enums.AuthMethod;

/**
 * Sign-in with a login QR issued by this app (change request 2026-12-15, docs/decisions.md).
 *
 * <p>The QR is a bearer credential: whoever holds it signs in with the employee's full roles, as
 * with SSO. So it is signed ({@link LoginQrCodec}), never stored usable, revoked by reissuing it,
 * refused once the employee has left, and every issue and every admin look at it is audited.
 */
@Service
public class LoginQrService {
  private static final int MAX_KEY_ID_ATTEMPTS = 5;

  private final EmployeeRepository employees;
  private final SessionService sessions;
  private final ClockService clock;
  private final AuditService audit;
  private final LoginQrCodec codec;

  public LoginQrService(
      EmployeeRepository employees,
      SessionService sessions,
      ClockService clock,
      AuditService audit,
      AppProperties properties) {
    this.employees = employees;
    this.sessions = sessions;
    this.clock = clock;
    this.audit = audit;
    this.codec = new LoginQrCodec(properties.loginQrKey());
  }

  /** The employee's current login QR; both fields are null until one is issued. */
  public record LoginQrView(@Nullable String qrText, @Nullable String issuedAt) {
    static final LoginQrView NONE = new LoginQrView(null, null);
  }

  public record SignedIn(String employeeId, SessionService.Created session) {}

  @Transactional
  public SignedIn login(String qrText, String userAgent) {
    LoginQrCodec.Parsed parsed = LoginQrCodec.parse(qrText).orElseThrow(LoginQrService::invalid);
    Employee employee = employees.findByQrKeyId(parsed.keyId()).orElse(null);
    // An unknown key id still costs one HMAC, so timing does not tell which ids exist.
    boolean valid = codec.verify(parsed, employee == null ? "" : employee.getId());
    if (employee == null || !valid || !employee.isActive()) {
      throw invalid();
    }
    return new SignedIn(
        employee.getId(), sessions.create(employee.getId(), AuthMethod.QR, userAgent));
  }

  /** The caller's own QR. Not audited: it is their own credential. */
  @Transactional(readOnly = true)
  public LoginQrView own(String employeeId) {
    return view(employees.findById(employeeId).orElseThrow());
  }

  /** Issues the caller's QR, or a new one that revokes the previous QR. */
  @Transactional
  public LoginQrView issueOwn(String employeeId) {
    Employee employee = employees.findById(employeeId).orElseThrow();
    return issue(employee, employeeId, "auth.qr.issued", null);
  }

  /** An admin looks at an employee's QR to print it. Audited, since it hands over a credential. */
  @Transactional
  public LoginQrView viewForAdmin(String actorId, String employeeCode) {
    Employee employee = byCode(employeeCode);
    LoginQrView view = view(employee);
    if (view.qrText() != null) {
      audit.log(
          AuditService.Entry.of(actorId, "employee.qr.viewed", "Employee", employee.getId())
              .withAfter(Map.of("issuedAt", view.issuedAt())));
    }
    return view;
  }

  /** An admin issues or reissues an employee's QR (e.g. a lost badge). */
  @Transactional
  public LoginQrView issueForAdmin(String actorId, String employeeCode, @Nullable String reason) {
    Employee employee = byCode(employeeCode);
    if (!employee.isActive()) {
      throw ApiException.invalidState("Employee has left", null);
    }
    return issue(employee, actorId, "employee.qr.issued", reason);
  }

  private LoginQrView issue(
      Employee employee, String actorId, String action, @Nullable String reason) {
    Instant now = clock.now();
    Map<String, Object> before = new LinkedHashMap<>();
    before.put("issuedAt", Times.iso(employee.getQrIssuedAt()));
    employee.setQr(uniqueKeyId(), now);
    employees.save(employee);
    // Only times, never the QR text or its key id (docs/security.md).
    audit.log(
        AuditService.Entry.of(actorId, action, "Employee", employee.getId())
            .withBefore(before)
            .withAfter(Map.of("issuedAt", Times.iso(now)))
            .withReason(reason));
    return view(employee);
  }

  private String uniqueKeyId() {
    for (int i = 0; i < MAX_KEY_ID_ATTEMPTS; i++) {
      String keyId = LoginQrCodec.newKeyId();
      if (!employees.existsByQrKeyId(keyId)) {
        return keyId;
      }
    }
    throw new IllegalStateException("Could not draw an unused login QR id");
  }

  private LoginQrView view(Employee employee) {
    if (employee.getQrKeyId() == null) {
      return LoginQrView.NONE;
    }
    return new LoginQrView(
        codec.encode(employee.getQrKeyId(), employee.getId()), Times.iso(employee.getQrIssuedAt()));
  }

  private Employee byCode(String employeeCode) {
    return employees
        .findByEmployeeCode(employeeCode)
        .orElseThrow(() -> ApiException.notFound("Employee not found"));
  }

  private static ApiException invalid() {
    return new ApiException(HttpStatus.UNAUTHORIZED, ApiErrorCode.QR_INVALID, "Invalid login QR");
  }
}
