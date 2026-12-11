# Security checklist

The API is Java (`apps/api`) since J3; checks name its tests (`apps/api/meal-api/src/test/...`) and the web's (`apps/web`). Run through this list before closing any phase or change request (AGENTS.md rule 14), and add to it when a review finds something new. Each item names the check that guards it, if there is one.

## Credentials (PIN, session, secrets)

- [ ] **The PIN only travels in a POST body over HTTPS.** Never in a URL, a query string, a header we log, or a GET form. Forms with a PIN input use `method="post"`, so a submit before hydration does not fall back to GET (`apps/web/src/components/forms.test.tsx`).
- [ ] **Production runs on HTTPS only.** The api refuses to start in production without `COOKIE_SECURE=true` (`AppPropertiesTest`, `ProductionSafetyTest`). TLS terminates at nginx or at the load balancer in front of it (`docker/nginx.conf`).
- [ ] **No response carries a PIN hash, a token hash or a configured secret.** Read only the fields you return (`select` or a mapped view), never a whole `Employee`/`AuthSession` row (`SecretsTest`; add every new read endpoint to its `READS`, the P2 registration reads included).
- [ ] **Errors do not echo what was sent.** Validation errors give the path and a message, never the received value (`HttpBasicsTest`).
- [ ] **Unexpected errors reveal nothing.** Anything the API did not throw on purpose answers a bare 500 `INTERNAL`; the exception and its message (which may hold SQL or data) go to the server log only (Java: `ApiExceptionHandler`, `HttpBasicsTest`).
- [ ] **Timestamps are UTC whatever the JVM zone.** `JdbcClient` code converts through `SqlTime`, Hibernate through `hibernate.jdbc.time_zone=UTC`, and the Java tests run in Asia/Ho_Chi_Minh, so a lock or a session expiry is never off by seven hours.
- [ ] **Configuration never prints a secret.** `AppProperties` and `DatabaseUrl` leave the session secret, the Entra client secret, the DMP password and the database password out of `toString()`, so a startup log or an error page cannot show them (`AppPropertiesTest`, `DatabaseUrlTest`). New configuration records with a secret follow the same pattern.
- [ ] **DMP errors shown to the HC admin carry no credential.** A failed sync stores the `DmpException` message in `SyncRun.error` (shown on `/admin/today` and `/system`): an HTTP status, a timeout or a parse problem with the endpoint path. The service password only travels in the login body and is never part of a message; the company code in the query string is not a secret (`HttpDmpClientTest`).
- [ ] **Secrets never go into `AuditLog` before/after, logs or exceptions.** The temporary PIN from a reset is returned once to the admin and is not stored or audited in clear.
- [ ] **No API answer is cached:** `Cache-Control: no-store`, `nosniff`, no `X-Powered-By` (`SecurityHeadersFilter`, `HttpBasicsTest`, `SecretsTest`).
- [ ] **The session token stays in the httpOnly cookie,** never in a response body, `localStorage` or a URL (`AuthFlowTest`).
- [ ] **Nothing secret is committed;** `.env.example` holds placeholders only.
- [ ] **Kubernetes secrets stay out of Git.** The API's `meal-api-secrets` and the database's `meal-postgres` are created by hand in each namespace (`k8s/README.md`); only the local kind overlay generates them, with the development values of `.env.example`.
- [ ] **Fake demo data in UAT never weakens the API.** `k8s/jobs/seed-demo-data.yaml` seeds in its own short-lived process (development mode, no web server); the meal-api Deployment stays `NODE_ENV=production` (no mock sign-in, no fake time, Secure cookies). Every fake account starts with the same `SEED_INITIAL_PIN`, so it is random, kept to the testers, changed at the first sign-in (`pinMustChange`), and PNJP000004 (system admin) signs in first. The seed log names the demo accounts, never the PIN. Real DMP data starts from an empty database, never mixed with the fake rows. Check (2026-12-10, kind): the Job seeded an empty database, the API in UAT configuration answered 401 to a wrong PIN and 200 with `pinMustChange: true` to the seed PIN. The workflows read registry credentials from optional repository secrets and never print them.
- [ ] **The API knows the browser used HTTPS behind the TLS-terminating proxy.** nginx passes the proxy's `X-Forwarded-Proto`/`X-Forwarded-Host` on (falling back to `$scheme`/`$host`), and Tomcat's RemoteIpValve trusts them only from private addresses (Spring Boot defaults). A client inside the LAN that bypasses the proxy can claim https, which only changes how the API sees the request: cookies are `Secure` from `COOKIE_SECURE`, and redirects are relative. Check: `curl -H 'X-Forwarded-Proto: https' <nginx>/api/openapi.json` (API docs on) lists an `https://` server.
- [ ] **The pods run as non-root** with a read-only root filesystem, no capabilities and no service-account token (`k8s/base/deployment.yaml` in both repositories).

## Access

- [ ] Every endpoint has an explicit `@Public`, `@Authenticated` or `@RequirePermission` (the interceptor denies a route without one), and every admin endpoint has a 403 test for out-of-scope access (`AccessControlTest` checks every route declares a rule; `OrgTest`, `MenuTest`, `AdminSettingsTest` and `RegistrationTest` sweep the P1 and P2 endpoints with employee, other-workshop dept-admin and, where the matrix excludes them, system-admin sessions).
- [ ] **Only the HC admin picks the fallback meal unit** (CR 2026-11-04): `isFallbackMealUnit` goes through `PATCH /admin/org/units/{id}` (`ORG_MANAGE`, factory-checked like the other fields); a dept admin gets 403 (`OrgTest.fallbackMealUnit`). The change is audited on both the new and the previous node.
- [ ] Ids taken from the URL or body are checked against the caller's scope (factory, org unit, canteen), not only against existence. Every service loads the row and compares its `factoryId` with the caller's before acting; another factory's id answers 404 like a missing one. The bulk grid and its Excel import also check every employee code in the body against the org node of the URL (`NOT_IN_UNIT`), so a dept admin cannot write meals for someone outside their units by naming them (`RegistrationTest`).
- [ ] **P3 attendance routes check the employee in the URL against the caller's units.** `/api/admin/today/employees/{code}/{presence,meals}` use the employee scope and look the employee up inside the caller's factory; `/api/admin/today` filters by list scope and `orgUnitId` only narrows inside it; the re-run is `sync.manage` only (`AttendanceTest.scope`, `AttendanceTest.forbidden`).
- [ ] **A presence confirmation's reason stays with admins.** `/admin/today` shows it to dept and HC admins; the employee's `/today` gets only "confirmed by an admin", with neither the reason nor the admin's name, and `/team` shows no attendance at all (BR-27, `AttendanceTest.confirmPresence`).
- [ ] **P4 routes follow the matrix: reconciliation is read by scope, everything else is the HC admin's.** `GET /api/admin/reconciliation` filters by list scope (a dept admin sees only their units; `orgUnitId` only narrows inside it). Finalizing, the final and forecast files and every adjustment route are `day.finalize`, `export.finalAndForecast` or `adjustment.manage` (HC admin, factory); `/admin/adjustments/employees/{code}` also checks the employee against the caller's scope, and the codes in an adjustment body are looked up inside the caller's factory only. Employees, system admins and dept admins get 403 (`CloseTest.forbidden`, `CloseTest.adjustments`).
- [ ] **An adjustment id from the URL is checked against the caller's factory.** `/api/admin/adjustments/{id}/export` loads the adjustment through its day's `factoryId`; another factory's or an unknown id answers 404 (`CloseTest.forbidden`).
- [ ] **The links from reconciliation to `/admin/today` carry only a day and an employee code** (`?date=…&q=…`), never a PIN or a token. The page keeps `date` only when it is YYYY-MM-DD and cuts `q` to 50 characters; `q` filters the rows the API already scoped to the caller, so a code outside their units finds nothing (`admin-today-screen.test.tsx`, `reconciliation-screen.test.tsx`, `AttendanceTest.scope`). The weekly forecast tab moved to `/admin/registrations`, which a dept admin can open: the tab is hidden for them and the API still answers 403 (`CloseTest.forbidden`).
- [ ] **Finalized data cannot be rewritten, even by a bug.** `FinalEmployeeLine`, `FinalCount`, `Adjustment` and `AdjustmentLine` refuse UPDATE and DELETE in the database (V7 triggers, `MigrationTest.writeOnceFinalization`); every normal edit route answers 409 `DAY_FINALIZED` once the day is finalized (`CloseTest.editsRejected`).
- [ ] **An adjustment's reason stays with admins.** The employee's `/today` and `/history` show only the final and effective counts and that the day was adjusted, never the reason or the admin's name (`CloseTest.adjustments`).
- [ ] **Cached data in the browser is per user.** A PIN sign-in drops every cached query, and the banners key holds the user id, so a second person signing in in the same tab does not see the first person's data (`apps/web/src/components/forms.test.tsx`, `banner-area.test.tsx`). Microsoft sign-in is a full page load, which starts with an empty cache.
- [ ] **The Microsoft transaction cookie cannot be forged or replayed late:** HMAC-SHA256 with `SESSION_SECRET`, compared in constant time, 10-minute expiry judged by `ClockService` (`EntraSignInTest`). The id_token is checked for signature, issuer, audience and nonce (`OidcEntraProviderTest`).
- [ ] **Wrong PINs are counted even though the request fails** (the transaction does not roll back on the 401), so the lock after `pin.maxAttempts` holds (`AuthFlowTest`).
- [ ] Development-only routes (fake clock, mock Microsoft page, `/api/openapi.json`) are not mounted in production (`AppProperties` refuses the settings; the fake clock route only exists under `FakeTimeAllowedCondition`, the API description only with `API_DOCS_ENABLED=true`; an unknown `APP_ENV`/`NODE_ENV` also stops the Java API, so it never counts as "not production").

## Input and output

- [ ] Every body and query is validated on the server with Jakarta Bean Validation (`@Valid` on record DTOs) or `JsonBody` for PATCH bodies. A number that must be whole is read as a double and checked, so 1.5 is refused instead of being truncated to 1 (`RegistrationTest`: quantities, extra meals).
- [ ] Uploads have a size and row limit and are parsed, never executed; a file that is not the template is rejected. 5 MB per file (`spring.servlet.multipart`), 20,000 mapping rows, 2,000 library rows and 2,000 registration rows, `.xlsx` only through Apache POI, whose XML parsing has external entities off and whose zip reader refuses archives that inflate suspiciously (`OrgTest`, `MenuTest`, `RegistrationTest` "not the template").
- [ ] The caterer's files (final count, box labels, weekly forecast, adjustment supplements, `CloseWorkbooks`) write names and the adjustment reason with `setCellValue(String)` and counts as numbers, so a dish, unit or reason starting with `=` stays text.
- [ ] Spreadsheet exports write user-entered text as text cells, never as formulas; a CSV export escapes a leading `=`, `+`, `-` or `@` (formula injection). `Xlsx.addRow` only calls `setCellValue(String)`, which POI stores as a string even when it starts with `=`; the registration template writes quantities as numbers and names as strings.
- [ ] The web app cannot be framed (`X-Frame-Options: DENY`, `frame-ancestors 'none'` in `apps/web/next.config.ts`).

## What we decided not to do

- **No hashing or encrypting the PIN in the browser.** Seeing your own PIN in the request payload in DevTools is expected: DevTools shows what the browser sends before TLS encrypts it, and only someone already at that browser can see it. A hash made in the browser would become the password (anyone who captures it can replay it), and a 6-digit PIN has only a million values, so any hash or challenge response captured from the network can be brute-forced in seconds. HTTPS is what protects the PIN in transit; the server stores only an argon2id hash and locks the account after `pin.maxAttempts` wrong tries.

## Open follow-ups

- A full Content-Security-Policy (scripts and styles) for the web app.
- Per-IP rate limiting on `/api/auth/pin/login`, in addition to the per-account lock.

## How to check (review of 2026-10-24)

```bash
cd apps/api && ./mvnw verify                        # SecretsTest (P0-P2 reads), AccessControlTest, AuthFlowTest, AppPropertiesTest, HttpBasicsTest
pnpm --filter @meal/web test -- forms               # PIN forms post natively
curl -sI localhost:3001/api/auth/me                 # cache-control: no-store, nosniff
```

In the browser: DevTools → Network → disable JavaScript, sign in, and check the URL stays `/login` with no `pin=`.
