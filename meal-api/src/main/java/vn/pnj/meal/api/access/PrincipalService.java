package vn.pnj.meal.api.access;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import vn.pnj.meal.api.db.Enums.AuthMethod;
import vn.pnj.meal.api.settings.SettingKey;
import vn.pnj.meal.api.settings.SettingsService;
import vn.pnj.meal.rules.access.Role;

/** Builds the request's view of a signed-in employee. */
@Service
public class PrincipalService {
  private final JdbcClient jdbc;
  private final SettingsService settings;

  public PrincipalService(JdbcClient jdbc, SettingsService settings) {
    this.jdbc = jdbc;
    this.settings = settings;
  }

  private record EmployeeRow(
      String id,
      String employeeCode,
      String name,
      String email,
      String status,
      String factoryId,
      String mealUnitId,
      String mealUnitPath,
      boolean pinMustChange) {}

  private record RoleRow(
      String role, String factoryId, String orgUnitId, String path, Boolean active) {}

  /**
   * Null when the employee may no longer sign in (unknown or left). A QR session gets the employee
   * role alone: a login QR is scanned on shared tablets and laptops, so it never opens an admin
   * screen or an admin endpoint, on any device (product owner, CR 2026-12-25).
   */
  public RequestPrincipal load(
      String employeeId, String sessionId, AuthMethod method, boolean autoSignOut) {
    Optional<EmployeeRow> found =
        jdbc.sql(
                """
                SELECT e.id, e."employeeCode", e.name, e.email, e.status::text AS status,
                       o."factoryId", e."mealUnitId", mu.path AS "mealUnitPath", e."pinMustChange"
                FROM "Employee" e
                JOIN "OrgUnit" o ON o.id = e."orgUnitId"
                LEFT JOIN "OrgUnit" mu ON mu.id = e."mealUnitId"
                WHERE e.id = :id
                """)
            .param("id", employeeId)
            .query(EmployeeRow.class)
            .optional();
    if (found.isEmpty() || !"ACTIVE".equals(found.get().status())) {
      return null;
    }
    EmployeeRow e = found.get();
    boolean shared = method == AuthMethod.QR;
    List<RoleRow> assignments =
        shared
            ? List.of()
            : jdbc.sql(
                    """
                SELECT r.role::text AS role, r."factoryId", r."orgUnitId", o.path, o.active
                FROM "RoleAssignment" r
                LEFT JOIN "OrgUnit" o ON o.id = r."orgUnitId"
                WHERE r."employeeId" = :id AND r."revokedAt" IS NULL
                ORDER BY r."createdAt", r.id
                """)
                .param("id", employeeId)
                .query(RoleRow.class)
                .list();

    Set<Role> roles = new LinkedHashSet<>();
    roles.add(Role.EMPLOYEE);
    List<String> deptAdminOrgUnitIds = new ArrayList<>();
    List<String> deptAdminPaths = new ArrayList<>();
    List<String> hcFactoryIds = new ArrayList<>();
    for (RoleRow a : assignments) {
      Role role = Role.valueOf(a.role());
      roles.add(role);
      if (role == Role.HC_ADMIN) {
        hcFactoryIds.add(a.factoryId());
      }
      if (role == Role.DEPT_ADMIN && a.orgUnitId() != null && Boolean.TRUE.equals(a.active())) {
        deptAdminOrgUnitIds.add(a.orgUnitId());
        deptAdminPaths.add(a.path());
      }
    }
    return new RequestPrincipal(
        sessionId,
        e.id(),
        e.employeeCode(),
        e.name(),
        e.email(),
        e.factoryId(),
        e.mealUnitId(),
        e.mealUnitPath(),
        List.copyOf(roles),
        deptAdminOrgUnitIds,
        deptAdminPaths,
        hcFactoryIds,
        method == AuthMethod.PIN && e.pinMustChange(),
        shared,
        autoSignOut);
  }

  /**
   * The shape of {@code SessionUser} in packages/shared, for /auth/me and sign-in.
   *
   * @param signedInWithQr a QR session: the employee role only, on a shared device (CR 2026-12-25)
   * @param autoSignOut set when the web signs out by itself (CR 2026-12-25): every QR session, and
   *     a PIN or SSO session of an employee without an admin role; null otherwise
   */
  public record SessionUser(
      String id,
      String employeeCode,
      String name,
      @Nullable String email,
      List<Role> roles,
      String factoryId,
      @Nullable String mealUnitId,
      List<String> deptAdminOrgUnitIds,
      boolean pinMustChange,
      boolean signedInWithQr,
      @Nullable AutoSignOut autoSignOut) {}

  /**
   * When the web signs out by itself, from the factory's settings.
   *
   * @param idleSeconds the web signs out after this long without a touch, click or key
   * @param successSeconds how long the success screen stays before it signs out
   */
  public record AutoSignOut(int idleSeconds, int successSeconds) {}

  public SessionUser toSessionUser(RequestPrincipal p) {
    AutoSignOut autoSignOut =
        p.autoSignOut()
            ? new AutoSignOut(
                settings.getInt(p.factoryId(), SettingKey.SESSION_SHARED_IDLE_SECONDS),
                settings.getInt(p.factoryId(), SettingKey.SESSION_SHARED_SUCCESS_SECONDS))
            : null;
    return new SessionUser(
        p.employeeId(),
        p.employeeCode(),
        p.name(),
        p.email(),
        p.roles(),
        p.factoryId(),
        p.mealUnitId(),
        p.deptAdminOrgUnitIds(),
        p.mustChangePin(),
        p.sharedSession(),
        autoSignOut);
  }
}
