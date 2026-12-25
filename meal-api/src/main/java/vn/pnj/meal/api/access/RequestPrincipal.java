package vn.pnj.meal.api.access;

import java.util.List;
import java.util.Set;
import vn.pnj.meal.rules.access.AccessPrincipal;
import vn.pnj.meal.rules.access.Role;

/**
 * The signed-in employee as the API sees them, loaded on every request (so a revoked role or a
 * departure takes effect at once).
 *
 * @param mustChangePin true only for PIN sessions of an employee whose PIN is temporary
 * @param sharedSession signed in with a login QR: a shared-device session that holds the employee
 *     role only, whatever the person's other roles (CR 2026-12-25)
 * @param autoSignOut the session ends when idle and the web signs out by itself (after the idle
 *     limit and after the success screen): QR sessions and employees without an admin role
 */
public record RequestPrincipal(
    String sessionId,
    String employeeId,
    String employeeCode,
    String name,
    String email,
    String factoryId,
    String mealUnitId,
    String mealUnitPath,
    List<Role> roles,
    List<String> deptAdminOrgUnitIds,
    List<String> deptAdminPaths,
    List<String> hcFactoryIds,
    boolean mustChangePin,
    boolean sharedSession,
    boolean autoSignOut) {

  public AccessPrincipal access() {
    return new AccessPrincipal(
        employeeId, Set.copyOf(roles), mealUnitPath, deptAdminPaths, hcFactoryIds);
  }

  /** HC and system admins may learn that something does not exist; others get 403 instead. */
  public boolean seesWholePopulation() {
    return !hcFactoryIds.isEmpty() || roles.contains(Role.SYS_ADMIN);
  }
}
