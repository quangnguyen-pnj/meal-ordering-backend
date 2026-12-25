# Decisions log

Choices made while building, where the plan (`docs/plan.md`, MVP Plan v1.1) was silent or a tool forced a trade-off. Newest phase last. Anything that changes a business rule belongs in `open-questions.md` instead.

## Phase 0 – Foundation

### Repository and tooling

- **One repo, `meal-ordering`.** A single pnpm + Turborepo monorepo (`apps/api`, `apps/web`, `packages/shared`).
- **`docs/plan.md` was not committed** in the original `meal-ordering` repo because it lists unpatched DMP security findings (section 8). Since the move to `meal-ordering-platform` the owner chose to commit it; making the repo private is recommended while those findings are open.
- **Keep the checkout path short on Windows.** `node_modules/.pnpm/...` plus a long parent folder exceeds the Win32 working-directory limit and breaks postinstall scripts (esbuild, Prisma, argon2) and Node's package lookup. `D:\Web Programming\Projects\meal` is fine.
- **pnpm 9.15.9** pinned via `packageManager`. Node **>= 22.12** is required because `openid-client` v6 is ESM-only and the CommonJS API loads it with `require()` of an ES module.
- **ESLint enforces plan rule 3** (`no Date.now()` / `new Date()` in business code) with `no-restricted-syntax`. Only the clock service, specs, tests and the seed are exempt.
- **No `nestjs-zod`.** The plan lists it, but a 20-line `ZodValidationPipe` (`apps/api/src/common/zod-validation.pipe.ts`) gives the same shared-schema validation without a dependency pinned to a Zod major.
- **Deferred stack items:** Motion, Zustand and dnd-kit (menu builder, P1), pg-boss and exceljs (first job / first export), Playwright (P7). Nothing in P0 needs them.

### Data model and rules

- **`AuthSession.method` (`PIN` | `ENTRA`) was added** to the table in plan 6.3. A forced PIN change only applies to PIN sessions; someone signing in with Microsoft must not be asked for a PIN they never use.
- **`Employee.mealUnitId` is the nearest flagged node even when that unit is invalid** (no floor or canteen, BR-63). Validity is derived by `resolveEmployeeMealAssignment`, so the "unassigned" list can say _why_ (no meal unit vs. invalid meal unit).
- **Cost-center precedence:** employee override, then inherited org mapping, then the cost center DMP supplied for the employee. This is one reading of "DMP is the default and an admin mapping overrides it" (BR-62) and is listed in `open-questions.md`.
- **`registration.close` stores the last accepted minute** (`{ weekday: 4, time: "23:59" }`). `regularCloseAt` adds one minute and returns the exclusive instant (Friday 00:00, BR-03). Only the regular close lives in P0; late publish (BR-04, BR-05) is P1.
- **Org paths** are materialized as `/<id>/<id>/` with a trailing slash so "is within" is `startsWith` and `/ou_2/` never matches `/ou_20/`.
- **Vietnam time is a fixed UTC+7** in `rules/time.ts` (no DST since 1975), so the shared package needs no timezone library.
- **Seed ids are deterministic** (`ou_<dmpCode>`, `fl_T1`, `cc_CC01`, ...) so tests and docs can name them. The PRNG is seeded, so the 1,700 employees are identical on every run. One argon2 hash of `SEED_INITIAL_PIN` is reused for all of them (hashing 1,700 PINs would take over a minute).
- **Placeholders in the seed:** DMP company code `PNJP`, caterer unit price 35,000 VND. See `open-questions.md`.

### Authentication

- **Sessions:** 32 random bytes in an httpOnly, SameSite=Lax cookie; only the SHA-256 is stored. Lifetime `SESSION_TTL_HOURS` (default 12). Expiry is judged by `ClockService`, so fake time also ages sessions.
- **PIN lock:** `pin.maxAttempts` / `pin.lockMinutes` come from `Setting`. The fifth wrong PIN locks the account and resets the counter. A locked account refuses even the right PIN. An unknown employee code runs a dummy argon2 verify and returns the same 401 body as a wrong PIN.
- **Changing a PIN** also checks the current PIN against the same lock counter, and ends the employee's other sessions. **Resetting a PIN** (admin) ends all of the employee's sessions, clears any lock, and returns the temporary PIN once; it is never written to the audit log.
- **Entra:** `ENTRA_MODE=oidc` uses OIDC Authorization Code + PKCE (`openid-client`). It is **untested against a real tenant** because the app registration does not exist yet. `ENTRA_MODE=mock` serves a local fake sign-in page and is **rejected at startup when `NODE_ENV=production`**. The PKCE verifier and state travel in a short-lived HMAC-signed cookie. Zero or several employees matching the email both end on the "account not linked" screen.
- **First system admin:** `FIRST_SYSTEM_ADMIN_CODE` is granted `SYS_ADMIN` at API start (and by the seed). If the employee does not exist yet it retries later (the P1 employee sync should call `SystemAdminBootstrap.ensure()`).

### Authorization

- **The permission matrix (plan section 3) is data** in `packages/shared/src/rules/permissions.ts`, evaluated as (role, action, scope). The API's global `AccessGuard` and the web navigation both read it; the API is the only enforcer.
- **Fail closed:** a route with none of `@Public`, `@Authenticated` or `@RequirePermission` is denied, and a test checks every real controller route declares one.
- **Scopes are declarative** (`{ type: 'employeeParam' | 'orgUnitParam' | 'list' | 'factory' | 'system' | 'self' }`), resolved by the guard, never inside handlers. `list` routes receive `req.listScope`, which the service turns into a Prisma filter.
- **403 vs 404:** a caller who could see the whole population (HC or system admin) gets 404 for a missing resource; everyone else gets 403, so a dept admin cannot probe which employee codes exist.
- **Extra endpoints beyond the plan's P0 list**, all behind the guard: `GET /api/employees` (scoped finder next to PIN reset, gated by `pin.reset`), `GET /api/system/sync-runs` (HC and system admins, exercises a role-level 403), `GET/PUT /api/dev/clock`, `GET /api/health`.
- **Fake time** (`CLOCK_FAKE_ENABLED`) is refused when `NODE_ENV=production`, both by env validation and by `ClockService`. The `/api/dev/clock` controller is only registered when fake time is allowed, requires a system admin, and is audited.

### DMP

- `DmpClient` has four read methods. `MockDmpClient` serves the same deterministic org tree and employees as the seed, plus attendance and leave from `src/dmp/mock/scenarios.json` (`on-time`, `late`, `forgot-to-check-in`, `morning-leave`, `afternoon-leave`, `api-error`, `too-little-data`), chosen with `DMP_MOCK_SCENARIO`.
- `HttpDmpClient` is a skeleton: service-token login, a request helper with the 10 s timeout and 3 retries with backoff. The endpoint methods reject with `NOT_IMPLEMENTED` until P1 (org, employees) and P3 (attendance, leave).

### Web

- **Next.js 15 (App Router), React 19, Tailwind CSS 3.4.** shadcn-style components are hand-written (`components/ui`). `output: 'standalone'` is switched on only with `NEXT_OUTPUT=standalone` (the Docker build), because tracing creates symlinks that ordinary Windows accounts cannot.
- **Navigation is derived from the permission matrix**, so it can disagree with the plan's 4.1 screen table in two places: the system admin also sees `/admin/org`, `/admin/master`, `/admin/employees`, and `/admin/settings`, because the matrix grants those. See `open-questions.md`.
- **Placeholder pages:** every route in the navigation registry renders "coming in phase Px" through one catch-all page; unknown routes are 404. The banner area exists but is fed an empty list until P1/P3/P4.
- **Auth gate:** `middleware.ts` only checks that the cookie exists; the `(app)` layout validates it against `/api/auth/me` on every request and redirects to `/login` or `/change-pin`.
- The browser only calls same-origin `/api`. In `pnpm dev` a Next rewrite proxies it to `API_INTERNAL_URL`; in Docker nginx does.

### Infrastructure

- **No Docker on the build machine**, so `docker-compose.yml` and the Dockerfiles were written but **not built or run here**. Their pieces were checked separately: the compiled API against a real PostgreSQL, the web production build in a browser, and the compose YAML parses.
- **Tests use a real PostgreSQL without Docker** (`embedded-postgres`, started by `apps/api/test/global-setup.ts`, initialised as UTF8 because the Windows default code page cannot store Vietnamese). `pnpm --filter @meal/api db:local` runs the same thing as a persistent dev database. Set `TEST_DATABASE_URL` to use an existing empty database instead.
- The compose stack runs with `NODE_ENV=development` and seeds on start so there is something to sign in with; production needs `ENTRA_MODE=oidc`, a real `SESSION_SECRET` and no seed.
- The API image keeps dev dependencies because the entrypoint needs the Prisma CLI (`migrate deploy`) and `tsx` (seed). Slimming it is a P7 job.
- **`pnpm dev` runs the API through `tsc-watch`, not `tsx`.** Nest resolves constructor dependencies from `emitDecoratorMetadata`, which esbuild (inside `tsx`) does not emit, so `tsx watch` crashed at boot and the web proxy answered every `/api` call with 500. `tsx` is still fine for the seed and scripts, which use no Nest DI.

## Phase 1 – Org structure and menu

### Data model

- **Migration `20261020000000_p1_org_menu`** adds `Dish`, `Dessert`, `MenuWeek`, `MenuDay`, `MenuItem`, `MenuDayDessert`, `Registration`, `ForecastLine`, `Notification`, `MappingImport`, plus `OrgUnit.dmpCostCenterCode`, `RoleAssignment.revokedAt` and `SyncRun.details`.
- **`Registration` and `ForecastLine` exist from P1, without their flows.** BR-14 (P1) has to move or flag registrations, and the P1 exit criterion "changing a mapping leaves existing snapshot rows unchanged" needs snapshot rows. Registration flows and the close-week job that writes `ForecastLine` stay in P2.
- **`ForecastLine` is write-once in the database**: a trigger rejects `UPDATE` and `DELETE` (rule 7). `FinalEmployeeLine` and `FinalCount` get the same trigger in P4.
- **Nothing on a menu is deleted.** Removed or replaced items and desserts get `removedAt`. A replaced item points to its replacement (`replacedByItemId`). BR-14's "move registrations to the replacement" is done literally: a new item is created and the registrations move to it, so forecast lines keep the item they were taken against.
- **Role assignments are revoked, not deleted** (`revokedAt`). Revocation takes effect on the next request, because the principal is loaded on every request. `FIRST_SYSTEM_ADMIN_CODE` does not re-grant a revoked first admin.

### Rules (packages/shared)

- `computeCloseAt` (BR-03, BR-04): published before the regular closeAt keeps it; at or after it, closeAt = publish + `registration.latePublishHours`. Publishing at exactly Friday 00:00 is already late, because closeAt is exclusive.
- `dayFreeEditDeadline` (BR-05) = the earlier of closeAt and the day's own `day.lockTime`.
- `lastAcceptedMinute` (BR-03 display): screens show closeAt minus one minute, worded "đến hết 23:59" ("until 23:59"). The same applies to a late closeAt (see Q19).
- `menuPublishWarnAt` / `isMenuPublishWarningDue` / `upcomingWeekStart` (BR-06): the warning concerns next Monday's week and starts at `menu.publishWarnAt` of the current week.
- `mealDisplayName` (BR-12) shows `[Loại] Tên món`, e.g. "[Chay] Gạo lứt muối mè", with literal brackets. The plan's example "Mặn Cá kho tộ" has none; the product owner chose brackets on 2026-10-21.
- `checkMenuMix` (BR-13): the usual mix (1 Chay, 1 Cháo, 2–3 Mặn) is a constant in the rule, not a setting; plan 6.4 has no key for it. It only warns.
- `planMenuDayEdit` (BR-11, BR-14): a saved day is a list of `{ id?, dishId }`. An existing id with a new dish is a replacement, a missing id is a removal, and the same dish twice on a day is rejected.
- `buildDmpTree` / `mapDmpLevel` (BR-61): the level is the depth from the root (assumption A14). Any duplicate code, unknown parent, cycle or 7th level rejects the whole tree.
- `validateMappingRows` (BR-64): a row states the complete mapping of its target, and a blank cell means "inherit". Exporting and re-importing the same file therefore changes nothing; a test proves the round trip. Employee rows may only set the cost center (BR-63).
- Mapping template (BR-64): the Mapping sheet has only the importable columns (Loại, Mã, Mã tầng, Mã nhà ăn, Mã trung tâm chi phí). Unit names are read-only, so the export lists them on the "Danh mục" sheet as a second table from column G (Mã đơn vị, Tên). Import checks the whole header row, so a file in the older layout with a name column in C is rejected (`TEMPLATE_MISMATCH`) instead of being read one column off.

### API

- **New endpoints**, all behind the guard with a 403 test each: `/api/admin/dishes`, `/api/admin/desserts` (`dishes.manage`); `/api/admin/menu/*` (`menu.manage`); `/api/menu/my-week` (`menu.registerOwn`, self); `/api/admin/master/*` and `/api/admin/org/*` (`org.manage`; sync is `sync.manage`); `/api/employees/:code/cost-center-override` (`org.manage`); `/api/admin/settings`, `/api/admin/supplier` (`settings.manage`); `/api/system/roles` (`roles.assignPrivileged`); `/api/me/banners`, `/api/me/notifications/:id/read` (any signed-in user, always filtered to the caller).
- **`GET /api/employees`** now returns the resolved meal unit, floor, canteen and cost center (with names and source), and filters by org node, floor, canteen, cost center, meal status and status. Floor, canteen and cost center are inherited values, so it filters after resolution in memory (about 1,700 employees).
- **Mapping import** is multipart (`file`, max 5 MB). The upload is validated and stored as `MappingImport` (PREVIEW or REJECTED); applying re-validates against current master data, locks the import row (`FOR UPDATE`) and writes every change plus one audit entry per changed target in one transaction. The second sheet of the export lists the valid codes.
- **Org sync** reads DMP first, validates, then writes everything in one transaction under a Postgres advisory lock. It never touches meal-unit flags or mapping, deactivates nodes missing from DMP, creates DMP-sourced cost centers it has not seen, recomputes meal units, then calls `SystemAdminBootstrap.ensure()`. Employees whose node is unknown are skipped and listed in `SyncRun.details`. New employees have no PIN, so they sign in with Microsoft or get a PIN reset.
- **`HttpDmpClient.getOrgTree` / `getEmployees`** are implemented with sequential pages of 500. Field names are a best reading of the survey and live in `dmp-parsers.ts` with a TODO (Q17).
- **Publishing a menu needs a saved week** and is a conditional update, so two clicks cannot both publish. A published week stays editable under BR-14 except for days whose lock has passed (Q15) and turning a serving day off (Q16).
- **BR-14 notices** go only to employees with registrations on the changed item. They are shown as dismissable banners.

### Jobs

- **pg-boss 10** (CommonJS; v11+ is ESM-only), in schema `pgboss`, both jobs scheduled with `tz: Asia/Ho_Chi_Minh`. `sync-org-employees` runs at 02:00. `menu-publish-warning` runs hourly and checks `menu.publishWarnAt` itself, so a changed setting needs no new schedule. The BR-06 banner is computed on every request, so the job only logs.
- **`JOBS_ENABLED`** (default true) turns pg-boss off; tests set it false and call the handlers directly.

### Web

- Screens: `/admin/dishes`, `/admin/menu`, `/admin/master`, `/admin/org`, `/admin/employees`, `/admin/settings`, `/system`, and `/week`, which shows the published menu read-only until registration arrives in P2. Other routes still use the placeholder.
- **Menu builder:** the week draft lives in a Zustand store (`lib/menu-builder-store.ts`, unit-tested); dnd-kit drags library entries onto day columns. Every drag action also has a button (select a day, then "Thêm"), so it works with a keyboard and on a tablet. The mix warning is computed live with the shared rule.
- The layout fetches `/api/me/banners` on every request. Notices can be dismissed.
- **"Đầu mối nhận cơm" is the UI name for the BRQ "đơn vị suất ăn"** (product owner, 2026-10-22): admins found "đơn vị suất ăn" unclear next to every node. Code, API and docs keep "meal unit" / BR-60. The "unassigned" tab is labelled "Chưa đăng ký cơm được", since it also lists employees whose meal unit lacks a floor or canteen.
- **`/admin/org` explains the meal-unit flag** instead of a bare checkbox:
  - A Có/Không choice says what each answer does for the node's employees.
  - A "Hiện trạng" line shows which meal unit the node's employees follow, where they eat, and how many cannot register.
  - Floor and canteen hints name the meal units a value set on this node reaches. A value with no reach is dimmed, because floor and canteen are only read at meal units (BR-63).
  - Cost center sits in its own "Chi phí" section, since it is resolved per employee.
  - The tree marks each node with its group: meal units show "Đầu mối nhận cơm · N người", other nodes show "→ <meal unit>", and nodes with employees but no meal unit show a warning.
  - "Chỉ xem đầu mối nhận cơm" lists every meal unit with its path, headcount, floor, canteen and validity.
  - The tree API now returns each node's effective `mealUnitId` (BR-60). Counts and reach are derived client-side in `lib/org-tree.ts`.
- **Dept admins add up down the tree:** an assignment covers its node and everything below it (path prefix). An admin assigned lower down is added to the ones above, not swapped in. The node panel lists the admins assigned there, and separately "Quản lý từ cấp trên" with the admins of active ancestors. Those have no "Thu hồi" button; they are revoked on the node they were assigned to.

### Tooling

- **Tests on Linux without the embedded PostgreSQL's ICU 60:** set `TEST_DATABASE_URL` to an empty disposable database (the existing escape hatch). Test files clean up what they create, except `ForecastLine` rows, which are write-once by design.

## P1 UI review (between P1 and P2)

A UI/UX pass over every P1 screen, asked for after a review. No business rule changed; the only API change is that a removed-dish notice now carries `lockTime`.

- **Navigation:** screens that are still placeholders stay in the menu, greyed out with a "Sắp có" badge, and are not links (`NavItem.available`). Flip `available` when a phase delivers a screen. `/` still lands on `/today` (P2); its placeholder links to `/week` meanwhile.
- **Loading:** `app/(app)/loading.tsx` shows a skeleton while a screen renders, and the clicked menu item shows a spinner (`useLinkStatus`, Next 15.3+). Lists show skeleton rows instead of "Đang tải…".
- **Phones and desktops are both targets** (office staff and guards use phones; production workers have no phone at work and no company email, no kiosk). On phones the header is one row and the account block moved into the menu; the employee list turns into cards; tables scroll sideways instead of squeezing columns.
- **Dialogs instead of `window.confirm` and top-of-page forms** (`components/ui/dialog.tsx`, `useConfirm`). The one-time temporary PIN opens in a dialog that has to be acknowledged, so it can never appear off-screen.
- **Settings save together:** edits are drafts until "Lưu thay đổi (n)" in a sticky bar. Each changed key is still its own `PUT` (validated and audited per key); a partial failure keeps the failed drafts and shows the error on that row. Times are typed as 24-hour `HH:mm` text, because a native time input follows the browser locale (12-hour on English systems).
- **Org panel keeps auto-saving** (one audited `PATCH` per change, as before) but says what it saved and offers "Hoàn tác", which sends the previous value as another audited change.
- **Granting roles uses an employee search** (`EmployeePicker`, `/employees?q=`), so the admin sees the name before granting; it searches within the admin's own scope.
- **Menu builder:** each day has "Thêm món", which opens a picker; this replaces "select a day, then Thêm in the library". Dragging from the library stays on wide screens. The unusual-mix note (BR-13) only shows once a day has dishes. Publishing is confirmed in a dialog that repeats the deadline.
- **Login:** Microsoft stays on top (staff with a company email); code + PIN below for workers. PIN fields have a show/hide toggle. Employee codes are not upper-cased on the client while Q4 is open.
- **Rule 3 fix:** the "dish removed" notice said "trước 08:00"; it now uses `lockTime` from the notice payload (the `day.lockTime` setting when the menu was edited). Older notices without it say "trước giờ khóa".

### shadcn/ui throughout

- **Every UI primitive is shadcn/ui** (`apps/web/components.json`, style new-york, Tailwind 3 with `tailwindcss-animate`): Button, Input, Label, Card, Badge, Alert, Table, Tabs, Checkbox, Dialog, AlertDialog, Sheet, Select, Popover, Command, DropdownMenu, Tooltip, Separator, Skeleton and Sonner. Add new ones with `pnpm dlx shadcn@latest add <name>` from `apps/web`. Local changes to the generated files: 44 px touch sizes, `warning`/`success` variants on Alert and Badge, `CardTitle` is the page `<h1>`.
- **Selects follow the device** (`ResponsiveSelect`): a native `<select>` styled like the trigger when the primary pointer is a finger (`(pointer: coarse)`, phones and tablets), so the OS picker opens; the Radix Select with a mouse. Radix reserves `""`, so "Tất cả" / "Kế thừa" travel as a sentinel inside the component.
- **Dialogs return focus to their opener.** Radix only does that for a `Dialog.Trigger`; ours open from code (row menus, handlers), so `AppDialog` and `useConfirm` remember the opener when they open. Confirmations use AlertDialog (Cancel has the first focus, a click outside does nothing); the one-time PIN is an AlertDialog too.
- **Success messages are toasts** (Sonner), with "Hoàn tác" where a change can be reversed (org mapping, archiving a dish). Errors stay inline next to what failed.
- **Kept outside shadcn:** the org tree (no tree primitive), the menu builder's drag-and-drop (dnd-kit), the 24-hour time and PIN fields (built on Input).

### Menu builder drag and drop, and the block style

- **Dragging uses a `DragOverlay`** rendered on `document.body`. The library scrolls (`overflow-y: auto`), so a dish moved by a transform inside it was clipped as soon as it left the library. The entry stays in place, dimmed, and the moving copy says what the drop will do ("Thêm vào Thứ Ba" / "Đổi món …").
- **Dropping a dish on a dish replaces it** (BR-14 once published); dropping it anywhere else on the day adds it; a dessert always joins the day. With a pointer the dish under the cursor wins over its day (`pointerWithin`); keyboard drags use the nearest target. `resolveDrop` holds the rule and is unit-tested.
- **Below 1024 px (`lg`)** the library is hidden, so each day shows "+ Thêm món" and each published dish its "Đổi thành" select. From 1024 px up both are hidden and drag and drop is the only way (by choice of the administration).
- **Blocks are set apart by shadows, not borders**, on a faint warm page background (`--canvas`). Tokens in `tailwind.config.ts`: `shadow-block` (cards, panels, rows), `shadow-raised` (menus, popovers, select lists), `shadow-overlay` (dialogs, sheets, the drag copy). Not `shadow-card`: `card` is also a colour, and Tailwind would then generate a white shadow colour for the same class. Inputs keep their borders; tables keep light row dividers. Inner padding went from 12 to 16 px and page padding to 32 px on desktop.

## Phase 2 – Registration

### Rules (packages/shared)

- `validateDaySelection` (BR-20): any dish of that day's published menu, several dishes and types, each a non-negative integer; no row or 0 means no meal. The same item twice in one selection is rejected as ambiguous. The `maxPerDay` option is the hook BR-20 keeps for a future cap; every caller passes nothing (no cap).
- `employeeDayWindow` (BR-22 to BR-24): `OPEN` before closeAt and the day's lock, `AFTER_CLOSE` from closeAt (or once the snapshot exists) to the lock, `LOCKED` from `day.lockTime` on day D. A late closeAt never passes a day's own lock (BR-05).
- `adminDayWindow` (BR-21, BR-25): `ON_BEHALF` until the lock, then `EXTRA` until finalization. Finalization (DayClose) is P4, so for now the extra window also ends when day D ends (Q20).
- `forecastLinesOf` (BR-07): the forecast is active lines with a positive quantity. Lines waiting for reselection (BR-14) are not in it (Q21).
- `compareWithForecast` (BR-23) gives per-meal forecast, actual and difference. Screens use it to mark a day "Khác dự trù".
- `sameAsLastWeek` / `applyToWholeWeek` (BR-26) add up quantities by type and put them on the **first** dish of that type on the target day, as BR-26 says for "Same as last week". "Apply to whole week" uses the same rule for consistency. A type missing on the target day is reported, never invented. Nothing is saved until the user presses Save. (Removed on 2026-10-23, see below.)
- `isLostByLeaver` (BR-36): a leaver loses meals dated on or after `endDate`, unless that day's lock has already passed. Locked days are left to reconciliation (Q23).
- `DateStringSchema` now rejects impossible dates (`2027-02-30`), so a bad path or query date is a 400, not a 500.

### API

- **New endpoints**, all behind the guard. Each admin endpoint has a 403 test: `/api/registrations/me/{week,day,days/:date,history}` (`menu.registerOwn`, self); `/api/team` and `/api/team/units/:orgUnitId` (`team.view`); `/api/admin/registrations/{units,progress,not-registered}` (list scope); `/api/admin/registrations/units/:orgUnitId/{grid,days/:date}` (`registration.onBehalf`, org-unit scope); `/api/admin/registrations/employees/:code/extras` (`registration.addExtra`, employee scope).
- **Saves are all or nothing.** A week save validates every day first. One changed day that is locked rejects the whole save with `409 DAY_LOCKED` (new error code). A locked day sent unchanged is skipped, so `/week` can always send the full week. The grid saves one day for many employees; one bad row rejects the batch with `{ employeeCode, code, menuItemId? }` details.
- **Rows are never deleted** (rule 7). Removing a meal keeps the row with quantity 0. Saving a day with a new selection resolves its "needs reselection" rows by cancelling them.
- **The grid works on any org node in scope, not only meal units.** A dept admin assigned below a meal unit can still open their own team. Rows are employees below the node who can register, for one canteen at a time (the most common one by default). The response counts the employees it leaves out.
- **Extras (BR-25)** reuse the employee's row for that meal (one row per employee and item in the plan's model): quantity goes up, `isExtra` and `extraReason` are set, and the audit log keeps each addition with its reason.
- **Audit (BR-70):** employee changes after closeAt (`registration.changedAfterClose`), every admin on-behalf change per employee-day (`registration.onBehalf`), extras with their reason, the snapshot itself (`forecast.snapshot`), and each automatic cancellation (`registration.cancelledUnselected`, `registration.cancelledLeaver`, no actor). Employee edits before closeAt are not audited (neither admin actions nor changes after closeAt).
- **"Now" for screens comes from the API** (`now` in the day view, `upcomingWeekStart` from `/units`, the history range), so the web never reads the clock and follows fake time. The week view defaults to the first of the next two weeks that is published and still before closeAt (J1).
- `/team` shows only `key` (employee id), name, meals and eating; no code, no reason (BR-27). Search by code works on the server.
- The not-registered list (BR-21) is everyone in scope who can register, whose canteen's menu is published, and who has no meal in the week (or on the chosen day) (Q22).

### Forecast snapshot (BR-07)

- **`close-week` runs every minute** and snapshots every published week whose closeAt has passed (closeAt differs per week under BR-04). `reselect-deadline` also runs every minute (BR-14 at the lock). Both are idempotent.
- **Self-healing:** every registration request first takes any snapshot that is due, so a missed job never lets a later change into the forecast. Writes take `FOR SHARE` on the week row and the snapshot's conditional update takes the row lock. A write therefore lands either before the snapshot (it is in the forecast) or after it (it is a difference). After the lock, the write re-reads `closedAt` and audits accordingly.
- Snapshot lines carry the meal unit, floor and cost center resolved at that moment, plus the week's canteen (BR-64). The week becomes `CLOSED`, which every menu screen already treats as published.

### Jobs and sync

- **BR-36 in the org sync:** after employees are written, registrations on or after a leaver's `endDate` are cancelled in the same transaction. The count is in `SyncRun.details.mealsCancelledForLeavers`. Employees whose `endDate` is set in DMP cannot register for those days either.
- The BR-14 TODO in `menu.service.ts` is resolved by `ForecastService.cancelUnselectedAtLock`.

### Web

- Screens: `/week` (steppers, closeAt banner, BR-26 shortcuts, per-day lock and difference), `/today` (forecast vs current, countdown from server time, "Không ăn hôm nay", read-only after the lock), `/team`, `/history`, `/admin/registrations` (progress, not-registered, bulk grid with day tabs, Enter moves down, invalid cells on the row, extras with a reason after the lock), `/admin/print` (one table per day, same row order as the grid, browser print CSS).
- **Built on the shadcn/ui conventions of the P1 UI review** (merged from main before P2 closed): `ResponsiveSelect` for every select, Radix `Tabs` (also the grid's day tabs), shadcn `Table`, `WeekNav` with "Về tuần sắp tới", `LoadingRows`, `useConfirm` instead of `window.confirm` (leaving unsaved changes, "Không ăn hôm nay"), `AppDialog` for extras, toasts for success with errors kept inline, `shadow-block` day blocks, and the full-width sticky save bar of /admin/settings. The P2 screens are now `available` in the navigation.
- **Tablets keep the sidebar from `md`**, as main decided ("tables scroll sideways instead of squeezing columns"). At 768 px the bulk grid scrolls sideways with its name column pinned, so the row being typed is always identified. An earlier P2 draft moved the sidebar to `lg`; that was dropped in the merge.
- **P2 copy uses "Đầu mối nhận cơm"** for the meal unit, as decided on main (2026-10-22): the progress table column, `/team`'s intro, and the grid's skipped-employees and row-error texts.
- **A removed-dish notice (BR-14) links to `/week`** ("Chọn lại món"), because it now asks something of the employee before the lock.
- `registration-draft.ts` and `grid-draft.ts` hold the screen logic as pure functions with unit tests. The P1 read-only `week-menu-screen.tsx` is replaced by the registration screen.

### Tooling

- **`apps/web/tsconfig.json` maps `vitest` to the app's own copy.** pnpm installs two copies of vite/vitest (one per `jiti` peer). `@testing-library/jest-dom`'s vitest types resolved the hoisted copy, so `vitest.config.ts` saw a `defineConfig` without `test` and `pnpm typecheck` failed on a fresh install.
- **Linux without the embedded PostgreSQL's ICU 60:** run the API tests against a local server with `TEST_DATABASE_URL=postgresql://…/meal_test pnpm --filter @meal/api test`. Turbo does not pass that variable through, so run the API package directly. The e2e suite leaves write-once `ForecastLine` rows behind, so use a fresh database for each run.

## Change requests of 2026-10-23 (between P2 and P3)

A list of fixes and features from the product owner, with the answers to the questions asked back the same day. Like the P1 UI review, this is not a plan phase; it changes the rules below on the product owner's word, and P3 has not started. Migration `20261023000000_change_requests` converts existing rows; nothing is dropped.

### Fixes

- **Sunday was missing from the weekly menu.** `menuWeekDates` listed Sunday only when the `servingDays` setting included it, so it could never be turned on per week like Saturday. Every week now lists Monday to Sunday; `servingDays` still decides which days serve by default. The not-registered day picker also offers Sunday.
- **A dish could be added twice to the library.** Nothing stopped two dishes with the same name (a double click, or the same name typed again). Now:
  - Library names are stored trimmed with single spaces (`normalizeLibraryName`) and compared without case (`libraryNameKey`).
  - Adding, renaming or restoring an entry whose name matches another entry of the same canteen (and, for dishes, the same type) is refused with `409 CONFLICT`. An archived match counts too (`DUPLICATE_ARCHIVED`): the screen tells the admin to restore it instead.
  - Partial unique indexes on `(canteenId, typeId, lower(name))` for dishes and `(canteenId, lower(name))` for desserts, over non-archived rows, stop two concurrent requests. The migration archives later copies of names that were already duplicated (the oldest stays; menus keep their items).
  - The forms ignore a second submit while one is pending.
  - The same name with another type is another dish ("[Chay] Đậu hũ sốt cà" and "[Mặn] Đậu hũ sốt cà").

### Dish library per canteen; dish types as master data

- **`Dish` and `Dessert` belong to one canteen** (product owner's choice over sharing one dish between canteens). The migration puts each entry in the canteen of the first menu that used it, else the factory's first canteen. Lists, the menu builder and the import all take `canteenId`. A menu can only take new or replacement entries from its own canteen's library; entries already on a menu stay.
- **Dish types are rows** (`DishType`: code, name, colour `#rrggbb`, sort order, optional `minPerDay` / `maxPerDay`, active). The enum `CHAY` / `CHAO` / `MAN` became three rows with the plan's usual mix (Chay 1, Cháo 1, Mặn 2–3); the seed adds "Eat clean" with no bounds. Types are managed on the new "Loại món" tab of `/admin/dishes` (`dishes.manage`, HC admin) and are deactivated, never deleted. An inactive type takes no new dishes and is not checked by the mix note.
- **BR-12 display:** the text form stays `[Loại] Tên món` (`mealDisplayName` now takes the type name). Screens draw `[Loại]` in the type's colour at weight 600 (`components/dish-name.tsx`): library, menu builder, picker, `/week`, `/today`, the bulk grid.
- **BR-13:** `checkMenuMix` reads each type's bounds instead of a constant; still a warning only.

### Publishing a week

- **No draft step is needed.** `POST /api/admin/menu/weeks/publish` takes the same body as a save, saves it and publishes. "Lưu nháp" stays as an option. The old `POST /weeks/:id/publish` remains.
- **New rule:** every serving day needs at least one main dish and at least one dessert (`menuDayGaps` / `menuWeekGaps`). Publishing a week that lacks one fails with `409 MENU_INCOMPLETE` and the list of days; the builder disables "Công bố" and lists the days. Editing a published day must keep one of each. The usual mix by type is still only a warning.

### Replaced dish after closeAt (BR-14)

- When the HC admin replaces a dish, the moved registrations keep the old item in `Registration.replacedFromItemId`.
- An employee whose meal moved, when the replacement happened at or after the week's closeAt, sees a red line on the new dish ("Đã đổi món: bạn đăng ký …") on `/week` and `/today` (`replacedAfterClose`). Only that employee (product owner's choice): someone who picks the new dish later sees nothing. The existing in-app notice is unchanged.

### Pick-up floor per employee; cost center follows the org tree

- **`Employee.floorOverrideId`:** an HC admin (`org.manage`) sets the floor where one employee picks up their meal, e.g. an IT employee of floor 3 who sits on floor 1. A reason is required and the change is audited (`employee.floorOverride.set`). It stays until removed (no date range). The canteen still comes from the meal unit. An employee floor also stands in for a meal unit that lacks a floor, so that employee can register. Forecast lines keep the floor in effect when they were taken (BR-64).
- **Cost center follows the org tree.** Each centre or department has its own cost center and every cost of its employees (meals included) adds up there, so `resolveEmployeeCostCenter` is the inherited node mapping, then the DMP value as a default. **The per-employee cost-center override is no longer read**: the endpoint and screen are replaced by the pick-up floor, the column stays for the record (rule 7), and cost centers are no longer "in use" because of it. The mapping import's `EMPLOYEE` rows now set the pick-up floor only.
- Monthly and yearly cost per cost center is a report (P6); nothing is built for it yet.

### Week number

- `isoWeekOf` (ISO 8601: weeks start on Monday, week 1 holds the year's first Thursday). `WeekNav` shows "Tuần 44" above the range on every week screen.

### Filters by Khối / Trung tâm / Phòng ban

- `GET /api/employees/org-units` (`pin.reset` list scope) and `GET /api/admin/registrations/org-units` (`registration.notRegisteredList` list scope) return the active org nodes in the caller's scope with their DMP level name.
- `OrgLevelFilter` shows cascading selects (first level below the company, then its children; up to three levels), each labelled with the level name DMP uses ("Khối", "Phòng/Xưởng", "Trung tâm", ...). The deepest choice filters by subtree. On `/admin/employees` and the not-registered list (new `orgUnitId` query, applied on top of the guard's scope, so it never widens it).

### Excel imports

- **Dish library:** template download, then upload with `apply=false` (preview) or `apply=true`. A row is "Món chính" with a dish-type code, or "Tráng miệng". One bad row rejects the file; rows already in the library are skipped, so the same file twice adds nothing. Applied in one transaction with one audit entry (`dishLibrary.imported`).
  - The template's "Nhóm" cells are an Excel drop-down of the two groups on rows 2–2001 (the import limit). This only helps the user; the server still validates every row, because the drop-down can be bypassed by pasting or by other spreadsheet apps.
  - "Mã loại món" is free text (product owner, 2026-11-02; it was a drop-down pointing at a second "Loại món" sheet). The template is now one sheet: the active codes and names sit in columns E–F of "Thư viện món" as a lookup, after an empty column D. The parser reads only A–C, so lookup rows are never imported; the server checks each code (`TYPE_REQUIRED`, `TYPE_UNKNOWN`).
- **A unit's week of registrations** (the product owner's meaning of "danh sách đăng ký suất ăn"): the template is the bulk grid as a file (row 1 for people, hidden row 2 with `<date>|<menuItemId>` keys, current quantities filled in), only days still open for on-behalf entry. Upload validates the whole file (`validateRegistrationImport`); applying saves every changed day through the grid's own save, now able to take several days in one transaction (`saveGridDays`), so BR-20, BR-21 and the per-day audit apply unchanged. Same scope as the grid (`registration.onBehalf` on the unit).

### Removed

- "Giống tuần trước" and "Áp dụng cho cả tuần" (BR-26) are gone from `/week`, with their rules and tests.

## Security review of 2026-10-24

Reported: the PIN is visible in full in the browser's DevTools. The checklist that came out of the review is `docs/security.md` (AGENTS.md rule 13).

- **Fixed: a submit before hydration put the PIN in the URL.** The sign-in and change-PIN forms had no `method`, so on a slow network the browser sent a native GET to `/login?employeeCode=…&pin=…`, which then sits in browser history, proxy logs and the Referer header. Both forms now use `method="post"`.
- **Fixed: production could run over plain HTTP.** The api now refuses to start in production without `COOKIE_SECURE=true`, and `docker/nginx.conf` says where TLS must terminate.
- **Added: no caching of API answers.** `Cache-Control: no-store`, `X-Content-Type-Options: nosniff` and `Referrer-Policy: same-origin` on every `/api` response, and no `X-Powered-By`. The web app sends `X-Frame-Options: DENY` and `frame-ancestors 'none'`.
- **Checked, no leak found:** every read endpoint, called as each of the four roles, returns no PIN hash, token hash or secret; a rejected sign-in does not echo the PIN; the session token is only in the httpOnly cookie. `apps/api/test/security.e2e-spec.ts` keeps this checked.
- **Not changed: the PIN in the sign-in request body.** DevTools shows the request before TLS encrypts it, so only someone already at that browser sees it. Hashing the PIN in the browser would not help: the hash becomes the password, and a 6-digit PIN can be brute-forced from any captured hash. HTTPS protects it in transit, and the server stores only an argon2id hash.

## Pagination of lists (UI review, 2026-10-26)

- **One `Pagination` component (`components/ui/pagination.tsx`), 25 rows per page everywhere.** It shows "1–25 / 746", Trước / Sau, and page numbers with gaps from `sm` up ("Trang 2/30" on phones). It hides for a single page, and scrolls the list back into view when its top has gone above the screen.
- **Client-side paging (`usePagination`) for lists the API returns whole:** Đơn vị của tôi, Tiến độ and Chưa đăng ký, Thư viện món (main dishes and desserts), Danh mục, the org meal-unit list, the unassigned and missing-cost-center lists, the mapping import preview and errors, and sync runs. A factory has about 1,700 employees, so these answers stay small; the cost was rendering, not transfer (Chưa đăng ký was 746 rows, 37,000 px tall on a desktop and 67,000 px on a phone). Search or filter changes go back to page 1.
- **Nhân viên keeps server-side paging** (`limit`/`offset`), now 25 instead of 50 per page and with the same component.
- **Not paged, on purpose:** the bulk entry grid (Enter/Tab move through every row and a day saves as one batch), the print sheet, the org tree, the menu builder's library (scrolls inside its panel, with search) and the Excel import dialog (its error list scrolls).
- **Added with it:** a name/code search on Chưa đăng ký and a name search on the dish library (both filter the loaded list), and the team search now waits 300 ms before calling the API instead of calling it on every key. On phones Chưa đăng ký folds the unit columns under the name, so the table no longer scrolls sideways.

## Type, colour and phone layouts (UI review, 2026-10-26)

- **Font: Inter** through `next/font/google` (product owner, 2026-10-26, replacing Be Vietnam Pro). next/font downloads it at build time and serves it from the app, so browsers on the intranet never call Google, but the machine that runs `next build` needs internet access. The Latin and Vietnamese subsets are preloaded. System fonts stay as the fallback.
- **Type scale:** Tailwind's sizes, `text-xs` 12px and `text-sm` 14px. A step up (13/15px) was tried and judged too large with Inter (product owner, 2026-10-26). Page titles are 20px.
  - Inputs are 16px on phones, so iOS does not zoom in on focus, and 14px from `md`.
  - The Radix select (mouse only) is always 14px.
- **Warm palette:** text is a warm near-black (`24 14% 13%`) instead of navy, to sit with the orange primary and the warm canvas. Secondary text is a warm grey (`25 8% 40%`), about 5.9:1 on white. The old blue-grey (`210 13% 62%`) was about 2.6:1, below WCAG AA.
- **Green for "yes" states:** the `success` badge (eating, published, valid) uses a new `--success` green. It used the orange primary before, which read like a warning next to the red badges.
- **Tabs stay on one row and scroll sideways** on narrow screens, instead of wrapping into an uneven second row. A focused tab scrolls itself fully into view.
- **Nhân viên on phones:**
  - Only the search box shows. The other filters open in a bottom sheet from a "Bộ lọc" button, which shows how many filters are on; the sheet has "Xóa bộ lọc" and "Xem n người".
  - Each card's ⋯ menu sits next to the name, and the label column has a fixed width.
  - On desktop the actions column has no visible header, so the table fits a 1366px screen.
- **Đăng ký tuần** shows 3 day columns only from 1536px (`2xl`). Between 768 and 1535px it shows 2, so dish names do not wrap beside the steppers.

## Spacing for Inter (2026-10-26)

Inter has a tall x-height, so the old gaps looked cramped. Spacing goes up one step, mostly in shared pieces:

- **Line height:** `text-sm` 14/22px and `text-xs` 12/18px (about 1.55).
- **Cards:** the header gap goes from 6 to 8px, and padding is 20px on phones (24px from `sm`). Nested blocks (day cards inside a card) lose less width.
- **Sections inside a page card:** 24px apart, was 16px. Forms, dialogs and tab panels use 20px, and filter rows use 16px both ways. Tab panels sit 24px below their tabs.
- **Tables:** header rows 48px, cells 14px top and bottom. **Alerts:** 14px top and bottom.
- **Sidebar:** 24px between groups, 4px between items, and 8px under a group title.
- **Đăng ký tuần / Thực đơn tuần:** day blocks have 16px between rows (20px padding on desktop). Dish rows are 12px apart.
- **Nhân viên cards on phones:** small labels sit above their values in two columns. A long label ("Đầu mối nhận cơm") no longer squeezes the value.

## Đăng ký tuần: Dự trù tuần / Thực tế (product owner, 2026-10-27)

A display change only: one registration per employee-day as before, and the forecast is still the snapshot taken at closeAt (BR-07). No API, schema or rule change.

- **Before closeAt** `/week` shows only the "Dự trù tuần" tab, with the day cards and steppers. "Thực tế" is hidden: what the employee enters now becomes the forecast.
- **After closeAt** (`forecastTaken`) there are two tabs and "Thực tế" opens first (also after moving to another week).
  - **Dự trù tuần** is read-only: one table of the snapshot, a row per dish with a forecast (a dish served on several days shares a row by display name), a column per serving day and totals. Forecast on a dish replaced or removed after the snapshot (BR-14) is not among the day's items; it goes on a "Món đã đổi hoặc bỏ khỏi thực đơn" row, so the day totals still match the snapshot (`forecastGrid`).
  - **Thực tế** holds the day cards, editable until each day's lock (BR-23, BR-24). Each dish shows "Dự trù: n" and, when it differs, the difference "(+1)". This brings back the per-dish forecast line hidden on 2026-10-26, on this tab only; `/today` is unchanged.
- The draft lives above the tabs, so switching tabs keeps unsaved changes. The save bar shows only on the tab with the steppers.

## Thông báo thay đổi thực đơn hiện ngay, gộp gọn (2026-10-27)

Bug report: after an admin replaced a dish in Thực đơn tuần, the employee saw no notice; it appeared only later, together with the next one (removed dish). The API wrote each notice at once (BR-14, `menu.e2e-spec.ts`). The web read them only in the `(app)` layout on the server, and Next.js does not render a shared layout again on client navigation, so the list stayed as it was at the last full page load.

- **Banners are now a React Query list** (`GET /me/banners`), seeded from the server render. They are refetched on each page change, when the window regains focus, and every 60 s while the page is open. Dismissing a notice updates the list in place instead of `router.refresh()`.
- **After the HC admin saves or publishes a menu** the banner list is refetched, so the "menu not published" warning (BR-06) goes away at once. The HC admin's own notices also show at once.
- **Several notices fold into one box:** "Bạn có n thông báo mới về thay đổi thực đơn." with "Xem chi tiết" (a compact list, each item with "Đã xem"), "Đã xem tất cả", and "Chọn lại món" while one of them is a removed dish. A single notice is shown in full, as before. The box is amber when a dish has to be reselected (BR-14), grey otherwise. A notice that needs action comes first. System warnings (BR-06) stay as separate alerts.
- **Per user:** the banners key holds the user id, and a PIN sign-in drops the client query cache (it was kept before, so on a shared machine the next person could briefly see the previous person's cached week), so the next person to sign in in the same tab never sees the previous person's data.

## Bulk entry grid for large units (UI review, 2026-10-27)

A unit can have a few hundred people (Tổ Nhẫn: 296), so "Nhập theo bảng" was several thousand pixels tall: the dish header scrolled away and the totals sat at the very bottom.

- **Still not paged** (see "Pagination of lists"): "Lưu ngày" saves the whole unit, so a page would hide changes and invalid cells that the save includes or is blocked by, Enter would stop at the end of a page, and Ctrl+F would only search one page.
- **The grid scrolls inside a box about one screen high** (`100dvh − 11rem`, at least 22rem). Inside it the dish header (`top`), the name column (`left`) and the totals row (`bottom`) are sticky. The box is one scroll container for both axes, which is what lets the header stick: the old `overflow-x-auto` wrapper made it the sticky container without scrolling vertically. `isolate` keeps its z-indexes under the app's own sticky header. Scroll-padding and `scrollIntoView({ block: 'nearest' })` on Enter keep the focused cell clear of the sticky parts.
- **Toolbar instead of extra rows:**
  - Search by name or code, ignoring case and Vietnamese accents ("nguyen" finds "Nguyễn").
  - One "Lọc dòng" select with counts: Tất cả, Chưa có suất, Đã sửa chưa lưu, Có lỗi, Cần chọn lại món. Empty filters are disabled. A select is used instead of chips so the toolbar stays on one row, also on phones.
  - "Đang hiện n/N · Xóa lọc" only while filtering.
  - The day's window ("Nhập thay được đến …" or the locked warning) sits at the end of the same row. The entry hint moved behind an ⓘ popover, replacing a full-width alert.
  - Day tabs show "T2 02/11" on phones and a lock icon on days that can no longer be entered on behalf.
- **A status filter keeps the rows it matched when it was picked** (`gridFilterGroups`, snapshotted in `GridTab`). Typing a meal into a "Chưa có suất" row, or fixing a "Có lỗi" row, does not make it vanish under the cursor. The filter is worked out again when it is picked again, on another day, after a save or a discard, and falls back to "Tất cả" when nothing matches. The save bar links to "Xem dòng lỗi" / "Xem dòng đã sửa".
- **Totals are always the whole unit**, whatever is filtered; the totals cell says how many people that is. Row numbers stay those of the whole unit while filtering.
- **Shorter rows (about 48px on desktop):**
  - The row number moved into the name column, hidden on phones so more dish columns fit.
  - Badges sit on the code line.
  - An invalid cell is shown by its red border and a tooltip, no longer by an extra line of text.
  - "Thêm suất bổ sung" is a "+" icon button.
  - Cells are 36px high from `md` (44px on touch screens).
- **No table library.** TanStack Table would bring sorting, filtering and paging models, but the hard parts here are sticky layout, keyboard entry and dirty tracking, which it does not provide. A grid component (AG Grid, Glide) would not match the shadcn styling or the Vietnamese copy file. The unit sizes in the seed (up to about 300 people × 5–6 dishes) render without virtualisation. If typing ever feels slow, memoise the rows first; virtualisation (`@tanstack/react-virtual`) would break Ctrl+F and the Enter navigation, which looks cells up in the DOM.
- **Day tabs use manual activation** (`GridDayTabs`, fixed 2026-10-27). With Radix's default, a tab switches as soon as it gets focus. Closing the unsaved-changes confirm gives focus back to the clicked tab, so "Hủy" switched the day again and the confirm reopened every time. Now a click, Enter or Space switches the day; arrow keys only move the focus. Guarded by `registrations-admin-screen.test.tsx`.

## UI copy: "Đơn vị nhận cơm" (2026-10-27)

- **The `/admin/org` screen and its menu item are called "Đơn vị nhận cơm"** (was "Cơ cấu tổ chức"), at the PO's request. The name says what the screen is for: choosing which unit is the meal point and where it eats, rather than naming the data source. "Vị trí nhận cơm" was turned down because it overlaps with the "Nhà ăn, tầng, trung tâm chi phí" catalogue and leaves out cost centers and department admins. The intro leads with the task and mentions DMP last. The tab "Cây tổ chức" and the phrase "theo cơ cấu tổ chức" (cost center source) stay, because there they mean the org tree itself. The URL is unchanged.

## Java migration – J0, foundation (2026-10-28)

Company standard: the backend moves to Java (plan v1.2). The repository moved to `meal-ordering-platform` with its full history; `docs/plan.md` is now committed at the owner's request.

### Stack

- **Java 25 (LTS) + Spring Boot 4.1 (Spring MVC on virtual threads), Maven with the wrapper.** The runtime travels inside the Docker image (`eclipse-temurin:25-jre`), so servers only need Docker, not a matching Java install. No Java EE application server: Spring Boot already uses the Jakarta EE pieces that matter (Servlet, Bean Validation, JPA) and runs as one self-contained process, which is what DMP, also Spring, does.
- **No WebFlux, no Lombok, no MapStruct, no Kotlin.** 1,700 users do not need reactive code; records replace Lombok; mapping is written by hand.
- **Two Maven modules.** `meal-rules` holds the pure business rules and depends on nothing but the JDK, so it stays a plain library like `packages/shared/rules` was; ArchUnit (`ArchitectureTest`) fails the build if it reaches for Spring, JDBC or the API. `meal-api` is the Spring Boot application, package `vn.pnj.meal.api`.
- **Java code style is Spotless with google-java-format** (2-space indent, matching `.editorconfig`), checked in `verify` and in `pnpm lint`.

### Layout during the migration

- **The NestJS API moved to `apps/api-legacy`** (package `@meal/api-legacy`) and the Java API took `apps/api` (package `@meal/api`), so the final layout needs no second rename. The legacy API still serves the web, Compose (`api` service) and the root `db:*` scripts until J3; its 190 tests still pass after the move.
- **Turbo runs Maven** through `apps/api/package.json` and `scripts/mvn.mjs`, which calls `mvnw` or `mvnw.cmd`: `lint` = Spotless check, `typecheck` = compile with tests, `test` = `verify`, `build` = `package`. `MAVEN_CMD` can point at an installed Maven instead of the wrapper. Turbo passes `JAVA_HOME`, `MAVEN_CMD`, `MAVEN_OPTS`, `JAVA_TOOL_OPTIONS` and `TEST_DATABASE_URL` through (`globalPassThroughEnv`); `TEST_DATABASE_URL` used to be dropped by turbo for the legacy tests too.
- **The Java dev server is `pnpm --filter @meal/api start:dev`, not `dev`,** so `pnpm dev` does not start two APIs on port 3001. Run it with `API_PORT=3002` next to the legacy API.

### Database

- **Flyway V1–V3 are byte-for-byte copies of the three Prisma migrations,** so the schema is identical by construction (`MigrationTest` checks the tables, the history and the `ForecastLine` write-once trigger). Prisma ids stay `text` (cuid); new rows may use other text ids later.
- **`FLYWAY_BASELINE_ON_MIGRATE`** (default false; true in `.env.example` for development) lets the Java API open a database the legacy API already migrated: Flyway records V3 as the baseline instead of re-running V1–V3. It has no effect on an empty database. From now on every schema change is a Flyway migration (AGENTS.md rule 13); the legacy Prisma schema is frozen.
- **One `DATABASE_URL` for everything.** `DatabaseUrl` turns the Prisma-style `postgresql://user:pass@host/db?schema=public` into JDBC settings (`schema` becomes `currentSchema`), applied by `DatabaseUrlEnvironmentPostProcessor` unless `spring.datasource.url` is set directly.

### Configuration

- **`AppProperties` keeps the `.env.example` names.** `application.yml` maps each variable onto the record, and the record's constructor applies every rule of the legacy `env.ts` (Entra and DMP settings required by their modes; in production no fake time, no mock Microsoft page, no example secret, `COOKIE_SECURE=true`), listing all problems at once. Locally the API also reads the repository `.env` (`MEAL_ENV_FILE`, set by the pnpm scripts); real environment variables win over the file.
- **The environment is `APP_ENV`, falling back to `NODE_ENV`,** so one `.env` serves the web and the API. An empty or unknown value stops the API: it must never count as "not production" and allow fake time.
- **Secrets stay out of `toString()`** of `AppProperties` and `DatabaseUrl` (docs/security.md).

### HTTP contract

- **`/api` prefix** through `WebConfig.addPathPrefix` for every `@RestController`, like the legacy global prefix; controllers map their own paths.
- **Every error is the legacy `ApiErrorBody`** (`statusCode`, `code`, `message`, optional `details` and `lockedUntil`). `ApiErrorCode` mirrors `API_ERROR_CODES` until the web reads the codes from OpenAPI (J3). Bean Validation errors become `VALIDATION_FAILED` with `details: [{ path, message }]`, without the value sent. An unknown method on a known path answers 404 `NOT_FOUND`, as NestJS did. Anything unexpected is logged and answered with a bare 500 `INTERNAL`.
- **Security headers** (`Cache-Control: no-store`, `nosniff`, `Referrer-Policy: same-origin`) on every answer, from a servlet filter; Tomcat sends no `X-Powered-By`.
- **`/api/health` is open** until the access guard arrives in J1 (`TODO(J1)` in `HealthController`); every other legacy route is J1–J3 work.

### Clock

- **`ClockService` wraps `java.time.Clock`** and is the only class allowed to read it; `ArchitectureTest` fails on `Instant.now()`, `LocalDate.now()`, `LocalDateTime.now()`, `new Date()`, `System.currentTimeMillis()` and friends anywhere else in main code. Fake time follows the legacy rules (CLOCK_FAKE_ENABLED, never in production). The BR-03 clock test moves over with `regularCloseAt` in J1; the dev clock endpoint needs the guard and the audit log, so it is J1 too.
- **`VnTime` uses the `Asia/Ho_Chi_Minh` zone from java.time** instead of the fixed +7 offset arithmetic of `time.ts`; the results are the same (no DST since 1975) and java.time handles ISO weeks. Its tests are the legacy ones plus a few edge cases.

### Tests

- **Embedded PostgreSQL 17 (`io.zonky.test:embedded-postgres`), no Docker needed.** It runs on Windows dev machines without Docker and on CI; the binaries come from Maven Central, and unlike the Node package it does not need ICU 60 on Linux. The test database is created as UTF8. `TEST_DATABASE_URL` (same form as `DATABASE_URL`) uses an existing empty database instead. If a CI with Docker appears, Testcontainers is a drop-in alternative.
- **Integration tests extend `IntegrationTest`** (whole app, MockMvc, real database, fake time allowed, jobs off).

### Docker

- **`docker/api.Dockerfile` is the Java image** (Temurin 25 JDK to build, JRE to run, Spring Boot layers, non-root user, curl only for the health check). Flyway migrates at startup, so it needs no entrypoint script. The legacy image is `docker/api-legacy.Dockerfile`.
- **Compose keeps the legacy `api`** for the web and adds `api-java` behind the `java` profile, on the same database, started after the legacy API has migrated it. **Not built here** (no Docker daemon in this environment); the same layered jar was extracted and started with `JarLauncher` against PostgreSQL 17 instead.

## Java migration – J1, P0 on Java (2026-10-28)

The P0 part of the API now runs on Java with the same HTTP contract: the existing web signs in (PIN and the mock Microsoft page), forces the PIN change, lists employees by scope, resets PINs and manages HC and system admins against the Java API with no change on its side. P1 and P2 screens still need the legacy API until J2 and J3.

### Scope of J1

- **Endpoints, in their current legacy shape** (not the historical P0 shape, so the web keeps working): `/api/auth/*` (PIN login, change, logout, me, Entra login, callback, mock page), `/api/employees` (finder, `org-units`, PIN reset, pick-up floor), `/api/system/sync-runs`, `/api/system/roles` (list, assign, revoke), `/api/dev/clock`, `/api/health`. The pick-up floor and the role screens came with P1 and the change requests, but they belong to the employee and system controllers ported here.
- **Rules in meal-rules:** time (J0), PIN lock, Entra email, the permission matrix with list scopes, mapping resolution (BR-60 to BR-63) and the BR-03 regular closeAt. The rest of the deadline rules (BR-04 to BR-06) come with menu publishing in J2.
- **Settings:** the 17 keys of plan 6.4 with their defaults and value checks (`SettingKey`), read through `SettingsService` with the legacy fallback (missing or malformed row → default). Editing them (`/api/admin/settings`) is J2.
- **Left for J2:** `/api/me/banners` (the web hides the banner area when it fails), the org sync and `HttpDmpClient.getOrgTree/getEmployees`, settings, master data, org, dishes, menus and the jobs.

### Choices that differ from plan 6.1 (plan updated)

- **Authorization is a Spring MVC `HandlerInterceptor` (`AccessInterceptor`), not Spring Security.** It needs the handler method's annotations and the path variables, which an interceptor sees directly; it is the same shape as the legacy Nest guard, with the same order (public → session → forced PIN change → fail closed → scope → matrix) and the same 401/403/404 answers. Spring Security's filter chain would have added CSRF, session and redirect defaults to switch off. Only `spring-security-crypto` is used, for argon2.
- **Entra sign-in uses the Nimbus OAuth 2.0 SDK directly**, the library under Spring Security's OAuth2 client. Spring's `oauth2Login` keeps its own routes and HTTP-session state; Nimbus lets the API keep `/api/auth/entra/login` and `/callback`, the HMAC-signed transaction cookie and the mock mode. The id_token is checked against the tenant's keys, issuer, audience and nonce. Still untested against a real tenant (no app registration yet), but `OidcEntraProviderTest` runs the whole Authorization Code + PKCE exchange against a local fake provider: wrong state, wrong nonce, a foreign signing key and a refused code are all rejected.
- **No Resilience4j:** the DMP client's retry is a 3-attempt loop with backoff and one re-login on 401, as in the legacy client.

### Data access

- **JPA entities without relationships.** Foreign keys stay plain id fields, so nothing loads lazily behind a service; reads that join or aggregate use `JdbcClient` with SQL. Hibernate keeps the quoted camelCase names (`PhysicalNamingStrategyStandardImpl` + `globally_quoted_identifiers`), Postgres enum columns bind through `PostgreSQLEnumJdbcType`, and JSONB columns are written with `JdbcClient` and `CAST(... AS jsonb)`. `ddl-auto` is `none`: Flyway owns the schema.
- **A JPQL enum literal does not work** (Hibernate casts it to a lower-case type name that does not exist); queries that filter on an enum value use native SQL.
- **Timestamps stay UTC in `TIMESTAMP(3)`.** Hibernate writes them with `hibernate.jdbc.time_zone=UTC`; `JdbcClient` code goes through `SqlTime`, never `java.sql.Timestamp`, because JDBC would apply the JVM zone (Asia/Ho_Chi_Minh in Docker). Tests run with `-Duser.timezone=Asia/Ho_Chi_Minh`, so a mix-up fails in CI. `ClockService.now()` keeps milliseconds only, like the columns.
- **Instants on the wire look like JavaScript's `toISOString()`** (`2026-10-19T01:15:00.000Z`), via one Jackson serializer, so `lockedUntil`, `createdAt` and the dev clock read the same as before.
- **New ids** are text, "c" + base-36 time + 16 random base-36 characters (`Ids`), next to the existing cuid ids.

### Seed

- **The Java seed writes the same rows as the legacy seed.** The tree, the master data and the employee generator (the mulberry32 PRNG and the largest-remainder allocation, ported bit for bit) were checked table by table: a Java-seeded and a legacy-seeded database give identical hashes for Employee (code, name, email, org unit, meal unit, start date), OrgUnit, Setting, RoleAssignment, Floor, CostCenter, DishType, Factory, Supplier and Canteen. Only the generated ids of employees, settings and role assignments differ. `SeedDataTest` pins four employees read back from a legacy-seeded database.
- **How to run it:** `pnpm --filter @meal/api db:seed`, `java -jar meal-api.jar seed`, or `SEED_ON_START=true`. It refuses to run in production, like the legacy one. The root `pnpm db:seed` still runs the legacy seed until J3 (both give the same data).

### Sign-in details

- **argon2 hashes are compatible both ways:** `PinHasher` uses the legacy parameters (16-byte salt, 32-byte hash, 4 lanes, 64 MiB, 3 passes) in the same PHC string. The Java side verifies a hash written by Node (`PinHasherTest`) and Node verified one written by Java.
- **Failed PIN attempts are committed even though the call ends in an error** (`@Transactional(noRollbackFor = ApiException.class)`), otherwise the lock after 5 attempts would never trigger.
- **`/api/dev/clock` exists only when fake time is allowed** (`FakeTimeAllowedCondition`), so it answers 404 elsewhere, as the legacy API did. It stays system-admin only and audited.
- **Status codes follow the legacy API,** including the ones NestJS chose by default: `POST /api/system/roles` answers 201, the other POSTs 200 or 204.

### OpenAPI

- **springdoc serves `/api/openapi.json`** when `API_DOCS_ENABLED=true` (`.env.example` and the Compose `api-java` service turn it on for development; off by default and in production). It is public like the legacy health route; it describes routes, never data. Generating the web's types from it is J3.

### Tests

- 140 Java tests: the rules (57), the legacy e2e suites for auth, RBAC, security and the seed, the employee finder and the role screens, the DMP mock and HTTP clients, the settings, and the OIDC flow. Every legacy P0 test has a Java equivalent; the BR-03 fake-time test from `clock.service.spec.ts` moved next to `regularCloseAt`.
- The `/system` role test checks access with `/api/system/sync-runs` instead of `/api/admin/settings`, which arrives in J2.
- **Checked with the real web app:** the Java API on port 3001 behind `next dev`, driven by Playwright: forced PIN change and sign-in with the new PIN, HC admin employee list, dept admin scope (837 employees, all under Xưởng Chế tác), system admin through the mock Microsoft page with the roles and sync-log screens. No 5xx answer.

## Java migration – J2, P1 on Java (2026-10-28)

The P1 part of the API now runs on Java with the same HTTP contract: org structure, master data, dish libraries, weekly menus, settings, banners and the background jobs. With the Java API alone, every screen of P0 and P1 works with the existing web. Only registration (P2: `/week`, `/today`, `/team`, `/history` and `/admin/registrations`) still needs the legacy API until J3.

### Scope of J2

- **Endpoints, in their current legacy shape:**
  - `/api/admin/settings` (list, `PUT /{key}`) and `/api/admin/supplier`.
  - `/api/admin/master/{canteens,floors,cost-centers}`.
  - `/api/admin/org/*`: tree, unit mapping, dept admins, unassigned and missing-cost-center lists, mapping export and import, manual sync.
  - `/api/admin/{dishes,desserts,dish-types}`, plus `/api/admin/dish-library/{template,import}`.
  - `/api/admin/menu/*` (canteens, week, save, publish, save-and-publish) and `/api/menu/my-week`.
  - `/api/me/banners` and `/api/me/notifications/{id}/read`.
- **Rules in meal-rules:**
  - Deadlines BR-04 to BR-06 (`computeCloseAt`, `dayFreeEditDeadline`, `menuPublishWarnAt`, `upcomingWeekStart`).
  - The menu rules (BR-08, BR-10 to BR-14, publishing gaps, `planMenuDayEdit`).
  - Library and mapping import validation.
  - The DMP tree builder (BR-61).
  - The two registration checkpoints the jobs need (BR-07 forecast lines, BR-36 leavers).
- **`HttpDmpClient` reads the org tree and the employee pages** (`DmpParsers`, the same field-name fallbacks as the legacy parsers, tested against a local fake DMP). Attendance and leave stay in P3.
- **The jobs need parts of P2,** so they came now. close-week (the BR-07 forecast snapshot), reselect-deadline (BR-14) and the leaver cancellation of the org sync (BR-36) live in `ForecastService`, ported from the legacy one. The registration API itself is J3.

### Choices

- **P1 tables are read and written with `JdbcClient`, not JPA entities.** The legacy code is mostly conditional updates, which an entity would have to emulate. Examples:
  - publishing runs `UPDATE ... WHERE status = 'DRAFT'`, so two clicks never both publish;
  - the snapshot takes `CLOSED` only when `closedAt IS NULL`;
  - BR-14 moves registrations in bulk;
  - jsonb payloads, enum arrays (`Dish.sessions`) and many one-off joins.

  SQL keeps each of these one statement, as in Prisma. JPA stays for the P0 sign-in tables. Plan 6.1 is updated.

- **PATCH bodies are read field by field (`JsonBody`).** A Java record cannot tell an absent field ("leave it") from an explicit `null` ("clear it, inherit again"), and the web relies on that difference for org mapping and dish-type bounds. Create bodies stay records with Bean Validation.
- **Excel uses Apache POI 5.5.1.**
  - 6.0.0 was released on 2026-10-19, too recently to adopt.
  - Cells are read as Excel shows them (`DataFormatter`), like ExcelJS's `cell.text`.
  - The library template keeps its "Nhóm" drop-down list.
  - Exports write text cells only.
- **Jobs run on `@Scheduled` + ShedLock.**
  - The schedules are the legacy ones, in Vietnam time: sync at 02:00, the menu warning hourly, close-week every minute, reselect-deadline every minute at :30.
  - `JobsConfig` (scheduling and the lock provider) exists only when `JOBS_ENABLED=true`. The handlers are plain methods that tests call directly.
  - **Flyway V4 adds the `shedlock` table,** the first schema change made outside Prisma. The legacy API's `prisma migrate deploy` ignores it.
  - The Compose `api-java` service keeps `JOBS_ENABLED=false` until J3, because the legacy API still runs the jobs on pg-boss.
  - If both APIs run locally with jobs on, both run them. Every job is idempotent: conditional updates and an advisory lock for the sync.
- **Settings are stored the way the Zod parse returned them:** unknown keys of a weekday-time value are dropped, and `24.0` is stored as `24` (`SettingKey.normalize`).

### Fixed on the way: database sessions are UTC

The PostgreSQL JDBC driver opens each session in the JVM's zone, which is Asia/Ho_Chi_Minh in the Docker image. A column default such as `"createdAt" DEFAULT CURRENT_TIMESTAMP` then stored Vietnam time in a UTC column, 7 hours ahead.

J1 relied on that default for sessions, role assignments and seeded rows. On `/system`, an assignment's date would have shown 7 hours late.

Every connection now runs `SET TIME ZONE 'UTC'` (`spring.datasource.hikari.connection-init-sql`). `MigrationTest` checks it under the Vietnam JVM zone of the tests, and fails without the setting. New J2 code also writes every timestamp explicitly from `ClockService`, so fake time applies.

### Tests

- **311 Java tests** (100 rules, 211 API), all passing in `mvnw verify` with the Spotless check.
- **Ported suites:**
  - `org.e2e-spec.ts` → `OrgTest`.
  - `menu.e2e-spec.ts` → `MenuTest`.
  - The settings, supplier, master-data, BR-06 and 403 parts of `admin.e2e-spec.ts` → `AdminSettingsTest`.
  - The P1 rule tests of `packages/shared` → `CloseAtTest`, `MenuRulesTest`, `LibraryImportTest`, `OrgImportTest`, `RegistrationRulesTest`.
- **The jobs:** `JobsTest` covers them with registrations written directly, because the legacy suite tests them through the registration API:
  - close-week snapshots active, positive lines once, with the mapping in effect;
  - a leaver loses the unlocked meals from the end date;
  - reselect-deadline cancels at the day's lock, once.

  `ShedLockTest` checks the lock provider on the V4 table.

- **Test changes:**
  - `SecretsTest` reads every new P1 endpoint.
  - The `/system` role test is back on `/api/admin/settings`.
  - With fake time frozen, audit rows share one timestamp, so tests that check the order of audit actions sort by physical row order (`ctid`; AuditLog is append-only).
- **Checked with the real web app:**
  - **Setup:** the Java API alone, with jobs on, on a Java-seeded database, behind `next dev`.
  - **Screens:** Playwright walked them as HC admin: master data, settings with the supplier price, the org tree with the BR-06 banner, dishes, the menu as a draft and then published, and employees. Then `/system` as system admin, the employee list as dept admin, and `/today` as an employee.
  - **Data flow:** dishes, a dessert and a published week were created through the web's own `/api` proxy. A mapping export re-imports as a preview with no changes, and a manual sync changes nothing on the seed.
  - **Jobs:** ShedLock rows for close-week and reselect-deadline appeared within a minute.
  - **Errors:** the only failing calls were `/api/registrations/me/day` from `/today`, which is J3. No 5xx and no error in the API log.

## Java migration – J3, P2 on Java and switch-over (2026-10-29)

Registration now runs on Java, so the web uses the Java API alone. The NestJS API, Prisma and the API-only parts of `packages/shared` are gone. The web's API types are generated from the Java API's OpenAPI description.

### Scope of J3

- **Endpoints, in their legacy shape:**
  - `/api/registrations/me/{week,day,days/{date},history}`.
  - `/api/team` and `/api/team/units/{orgUnitId}`.
  - `/api/admin/registrations/*`: units, progress, not-registered list and its org filter, the bulk grid and its day save, the Excel template and import, and extra meals.
  - The print page (`/admin/print`) uses the grid, so it needs no route of its own.
- **Rules in meal-rules:**
  - The day selection (BR-20) and the employee and admin windows (BR-21 to BR-25).
  - The forecast comparison (BR-23) and the registration import (`RegistrationImport`).
  - The P1 checkpoints (BR-07, BR-36) were already ported in J2.
- **Switch-over:**
  - The Compose `api` service is the Java API: jobs on, seeded on start, and `FLYWAY_BASELINE_ON_MIGRATE` so a volume the legacy API made still starts.
  - nginx is unchanged, since the Java API uses the same port and the same `/api` paths.
  - `pnpm dev` starts the Java API and the web; `pnpm db:seed` runs the Java seed.
- **Removed:**
  - `apps/api-legacy` (the NestJS API, its Prisma schema and migrations, the seed and the pg-boss jobs), its Dockerfile and entrypoint.
  - From `packages/shared`: the response types (now generated), the Zod request schemas only the API used, and the rules only the API ran: mapping, the three imports, registration, org sync, PIN lock, SSO email, closeAt and the menu edit plan.
  - Shared keeps what the web runs: the form schemas, roles, error and notification codes, settings, the permission matrix, the time helpers, `lastAcceptedMinute`, and the menu mix and publishing gaps.

### Choices

- **Registration uses `JdbcClient`, ported one to one from the legacy store.**
  - A write takes the week row `FOR SHARE`, and the snapshot's conditional update takes it exclusively. So a change lands either in the forecast or after it, never half in (BR-07, BR-23).
  - Rows are never deleted: a removed meal keeps its row with quantity 0.
- **Quantities are read as doubles.**
  - So 1.5 is reported per line as `QUANTITY_NOT_INTEGER` (BR-20), as Zod did, instead of failing the whole body.
  - An extra meal's quantity is a double too: Jackson would otherwise truncate 1.5 to 1 in an `Integer` field.
- **The three answers whose shape depends on a state are sealed interfaces with one record per state:** `/week`, `/today` and the employee's `/menu`. The JSON is unchanged, and the description says `A | B | C` with a literal `state`, so the web narrows on it as before.
- **The OpenAPI description now says exactly what the JSON holds** (`RecordSchemaConverter`):
  - Every component of a response record is required.
  - A component marked `@Nullable` (JSpecify, now also in meal-rules) is `T | null`, or optional in a `@JsonInclude(NON_NULL)` record.
  - A string with fixed values carries `@Schema(allowableValues)`.
  - The strings meal-rules sets (import error columns) and the banner parameters are described in `OpenApiConfig`, because meal-rules has no OpenAPI annotations.
  - Request bodies are left to their validation annotations.
  - The principal and the list scope no longer show up as query parameters.
- **Schema names are simple class names, so two classes with one name would merge.**
  - J1/J2 had eight such clashes (three `RowError`s among them). They were renamed: `LibraryImportError`, `MappingImportError`, `RegistrationImportError`, `RoleAssigned`, `DeptAdminAssigned`, one `DishTypeLabel`, and so on.
  - `OpenApiTest` fails on a new clash.
- **Two committed, generated files carry the contract:**
  - `apps/api/openapi.json` (sorted keys); `OpenApiTest` fails when it differs from what the API serves.
  - `apps/web/src/lib/openapi.d.ts` (openapi-typescript 7.13.0); a web test fails when it differs from what `openapi.json` generates.
  - `src/lib/api-types.ts` gives the generated types the names the screens used, and fails to compile if the web's error codes drift from the API's.
  - Before the web switched, a temporary type check compared every shared view type the web used with its generated twin, both ways, until there was no difference.
- **`pnpm db:local` (PostgreSQL without Docker) moved to the repository root** (`scripts/local-postgres.mjs`). The `@embedded-postgres/*` install scripts are allowed, because they link the bundled ICU libraries. Like any PostgreSQL, it refuses to run as root.
- **Old databases:** the `pgboss` schema left by the legacy jobs is unused; nothing reads it.

### Fixed on the way

`week-registration-screen.test.tsx` still looked for the tab names from before the copy change in 691047a ("Dự trù tuần", "Thực tế"), so its three tests failed on `main`. They now use the current copy.

### Tests

- **365 Java tests** (121 rules, 244 API), all passing in `mvnw verify` with the Spotless check. The web has 89 tests, shared has 25.
- **Ported suites:**
  - `registration.e2e-spec.ts` → `RegistrationTest` (32 tests): the P2 exit walk with fake time, the 50 × 5 grid, row-level rejections, progress and the not-registered list, self-healing snapshots, BR-14, BR-25, BR-27, BR-36, the org filter, the Excel import and every 403.
  - The P2 rule tests of `packages/shared` → `RegistrationRulesTest` and `RegistrationImportTest`.
  - The registration reads of `security.e2e-spec.ts` → `SecretsTest`.
  - Every legacy suite now has a Java port: auth, rbac, seed, security and admin (J1, J2), org and menu (J2), registration (J3).
- **Checked with the real web app:**
  - **Setup:** the Java API alone (jobs on, seeded on start) behind `next dev`.
  - **Data flow:** the HC admin published the coming week through the web's `/api` proxy.
  - **Employee:** `/week` was filled with the steppers and saved, with the toast showing 3 meals; `/today`, `/history` and `/team` (296 colleagues) were opened.
  - **Dept admin:** `/admin/registrations` (progress, the not-registered list, the grid tab) and `/admin/print` were opened. A day of 5 rows was saved through the grid API, and the Excel template downloaded.
  - **HC admin:** the factory progress was opened.
  - **Errors:** no API answer of 400 or more and no console error. ShedLock rows for close-week and reselect-deadline appeared, and the API log has no error.
- **Not run here:** the Compose stack, since this environment has no Docker. Its `api` service now builds `docker/api.Dockerfile` from J0. In J0 the image's layered jar was started with `JarLauncher`, but the image itself has never been built here. The compose file parses.

## Compose always seeds (2026-10-29)

- **Problem:** following the README (`cp .env.example .env`, then `docker compose ... --env-file .env up`) gave an empty database, so no demo account could sign in. `.env.example` sets `SEED_ON_START=false` for `pnpm dev`, and Compose read that value over its own default `${SEED_ON_START:-true}`. It was the only variable whose `.env.example` value differed from the Compose default.
- **Choice:** the `api` service sets `SEED_ON_START: 'true'` directly and no longer reads it from `.env`. The seed is idempotent (it only inserts missing rows, so changed PINs, settings and revoked roles stay as they are) and refuses to run in production, so a forgotten switch cannot put fake data into a real database: the api stops instead. A real deployment changes the line in the compose file, as its header says.
- **Rejected:** `SEED_ON_START=true` in `.env.example` (does not fix `.env` files already copied, and makes `pnpm dev` seed on every start); a separate `COMPOSE_SEED_ON_START` variable (one more variable for a development-only stack).
- **Checked:** with the existing `.env` (`SEED_ON_START=false`), `docker compose config` shows `SEED_ON_START: "true"` for `api`, and after recreating the api on an already seeded database the log shows `Seed complete` with the same counts (1,700 employees, 4 role assignments), `PNJP000001` signs in with the initial PIN, and the PIN `PNJP000003` had already changed is kept.

## Spec change v1.3: presence confirmed in DMP (2026-10-30)

- **Request (product owner):** production managers confirm in DMP, before finalization, that an employee who forgot to check in or arrived late is at work. They tick a box; the arrival time does not matter, and no reason is needed. DMP takes time-clock data every 5 minutes.
- **Choices (product owner, 2026-10-30):** a DMP confirmation counts as present (BR-30) and restores the meals automatically when it arrives before finalization, even for an arrival after 08:10 (BR-32). One that arrives after finalization adds nothing: it shows on the review list (BR-41) and the HC admin decides on an adjustment (BR-46). Confirming in the meal system (BR-33) stays as a fallback with an optional reason, still audited; AGENTS rule 6 names this exception.
- **Open:** how DMP exposes the confirmation in `/api/attendance` (Q32). Only the documents changed; the code comes with P3.

## Phase 3 – Attendance and day-D processing (2026-11-01)

### Rules (`apps/api/meal-rules`, package `attendance`)

- `AttendanceRules`: `checkInInTime` / `isPresent` (BR-30, v1.3: a check-in by the cutoff, or a manager's DMP confirmation whatever the time), `earliestCheckIn`, `afterSync` (BR-32: present per DMP becomes `PRESENT`; nothing else changes, so a check-in after 08:10 never restores and a sync never takes presence back; `ABSENT` is final), `cancelledAtCutoff` (BR-31), `mealsCount`, `safetyCheck` (BR-34), and the schedule checks `isPollDue`, `isCutoffDue`, `canConfirmPresence`. Every time comes in as an argument; the cutoff, poll start, interval and threshold are settings.
- **The cutoff is the last accepted minute** (08:10:59 counts), like `registration.close` (Q30).
- `DayCases.casesFor` (BR-41) gives the cases of one employee's day: provisionally cancelled, not eating, reduced, added (also without a forecast), dish changed, extra, presence confirmed by an admin, confirmed in DMP without a check-in in time, full-day or morning leave with meals. No difference cases before the forecast is taken. Only full-day and morning leave count as "on leave with meals"; afternoon leave keeps lunch (Q33, product owner 2026-11-01).

### Data (Flyway V5)

- **Registrations are never touched by attendance.** `DailyPresence` (one row per employee and day) holds the state; meals of a `PROVISIONAL_ABSENT` employee simply stop counting (plan 6.3: "actual is computed from active registrations and day-D presence"). A restore or an admin confirmation changes the presence row only, so nothing has to be rebuilt.
- `DailyPresence` keeps the earliest check-in seen, the first sync that saw a DMP confirmation (`dmpConfirmedAt`), when it was provisionally cancelled and restored, and the admin confirmation (who, when, optional reason).
- `LeaveFlag` (BR-35): one flag per employee and day; a flag DMP stops returning gets `removedAt`, never deleted (rule 7). Morning plus afternoon on the same day is a full day.
- `AttendanceDay` (new, not in plan 6.3): the cutoff run of a factory's day, with its outcome (`CANCELLED`, `HELD_SYNC_FAILED`, `HELD_TOO_FEW_PRESENT`) and counts. It makes the cutoff run once, and it is what the BR-34 warning and the sync panel read.
- `SyncRun` gets `factoryId` and `date`, so the latest attendance run of a day can be found.

### Sync, cutoff and jobs

- **`AttendanceService.syncAttendance`** reads the whole day (DMP has no time filter), keeps the earliest check-in and any confirmation per person, then writes in one transaction under a per-day advisory lock. Every run writes a `SyncRun`; a failed read writes nothing else. Employee codes DMP returns that are not in the factory are counted in `details.unknownEmployees`.
- **One `poll-attendance` job every minute** (`Jobs.pollAttendance`, ShedLock) does whatever is due on a serving day: a sync from `attendance.pollStart` every `attendance.pollIntervalMin`, and at the cutoff a fresh sync first, then the cutoff run. The plan's separate `provisional-cancel` job is that second step, so the two always run in order. `sync-leave` runs at minute 30 of every hour, today to 14 days ahead.
- **A missed cutoff is caught up by requests** (`/admin/today`, `/today`), without calling DMP: with no successful sync it is held (BR-34).
- **After a held cutoff only the HC admin's re-run cancels** (Q29). `POST /api/admin/attendance/sync` (`sync.manage`) syncs attendance and leave now and evaluates a held cutoff again; DMP failing answers `502 DMP_UNAVAILABLE`.
- **Audit (BR-70):** every automatic provisional cancellation and restore per employee (`presence.provisionallyCancelled`, `presence.restored` with the source, no actor), each cutoff run (`attendance.cutoff`), admin confirmations (`presence.confirmed`, reason optional), admin edits (`registration.adminEdit` with the reason) and manual sync triggers.
- **Until finalization exists (P4)** polling, confirmation and edits after the lock end with day D (Q31, `TODO(BR-43)`). The "DMP confirmation after finalization" exit criterion moved to P4 in the plan.

### DMP

- `HttpDmpClient.getAttendance` (`/api/attendance`, `fromDate = toDate` as dd-MM-yyyy, `companyCode` when set, pages of 500) and `getLeave` (`/api/daily-forecast?hasLeave=true`, ISO dates, `pageSize`). The parsers accept a Spring page, a `data`/`items` wrapper or an array; trust `last`/`totalPages` when present, else a short page ends. Date-times without an offset are Vietnam time (A7); a bare `07:45` takes the row's date. Field names are best guesses until `/v3/api-docs` is checked (Q17, Q32).
- `AttendanceRecord` gains `managerConfirmed`; a confirmed row may have no check-in. `NOT_IMPLEMENTED` is gone from `DmpException`.
- **Mock scenarios** `late-record` (08:05 rows that reach DMP at 08:20) and `manager-confirmed` (forgot to check in, or checked in at 08:25, then confirmed). An override's `arrivesAt` hides a row until that time of day D; the mock reads the API clock for it, fake time included.

### API

- `GET /api/admin/today?date&orgUnitId` (`presence.confirm`, list scope): everyone in scope with meals or a forecast on the day, with lines (current and forecast), presence, leave flag and cases, a summary, the day's menus and the sync status. The matrix row "Confirm presence; edit from 08:00 to finalization" is one action, so the list uses it too.
- `POST /api/admin/today/employees/{code}/presence` (`presence.confirm`, employee scope): BR-33 with an optional reason; confirming twice changes nothing.
- `PUT /api/admin/today/employees/{code}/meals` (`presence.confirm`, employee scope): BR-24, a day's complete selection after the lock with a required reason; meals added this way are flagged extra with that reason (BR-25). Before the lock it answers `409 INVALID_STATE` (register on behalf instead).
- `/registrations/me/day` adds `attendance` on day D itself: state, check-in, whether DMP or an admin confirmed, the cutoff and the leave flag. No reason and no admin name (BR-27 spirit: the employee sees what happened, not who said what).
- **Banners for HC admins:** `ATTENDANCE_SYNC_FAILED` while today's latest sync failed, `ATTENDANCE_CUTOFF_HELD` while the cutoff is held.

### Web

- `/admin/today` (now available in the navigation): date, search and org filter; sync panel with the re-run button for `sync.manage` roles; summary cards; "Tất cả" and "Ngoại lệ" tabs (provisionally cancelled first); presence badges with check-in time and confirmations; "Xác nhận có mặt" dialog with an optional reason; "Sửa suất" dialog with steppers and a required reason, shown only after the lock.
- `/today` shows a "Chấm công" block on day D: present, not yet (with the cutoff), provisionally cancelled (ask your manager), DMP or admin confirmation, leave flag.

### Tests

- `AttendanceRulesTest`, `DayCasesTest` (BR display names); `MockDmpClientTest`, `HttpDmpClientTest` (attendance and leave against a local fake DMP); `AttendanceTest` walks the exit criteria with fake time and one scenario per serving day, plus admin confirmation, edits after the lock, scope and 403s. `SecretsTest` reads `/api/admin/today`.
- The test database is shared by every test class, so `AttendanceTest` cancels its registrations at the end; otherwise the BR-36 leaver count of `RegistrationTest` saw them.

## Spec change v1.4: attendance after a held cutoff and after finalization (2026-11-01)

- **Q29 (product owner):** after a held cutoff (BR-34) only the HC admin's re-run cancels. This is what P3 already does (`AttendanceService.runCutoff` re-evaluates only with `reevaluate`); polls keep recording and restoring meanwhile.
- **After finalization (product owner):** the poll and the HC admin's re-run go on until `close.adjustmentDeadline` (10:30) but only record; nothing is restored and late DMP confirmations or check-ins are cases to review. No sync runs for the day after the deadline. Built in P4, with finalization; until then the P3 bound (end of day D, Q31) stays.
- **Q33 (product owner):** only full-day and morning leave count as "on leave with meals".

## Late and in-week menu publishing (2026-11-03)

- **Request (product owner):** a menu published inside its own week (e.g. week 45's menu published during week 45) must not count as a forecast; every registration of that week is an actual one. A menu published late but before the week starts (Friday to Sunday of week N-1) gets the closeAt the HC admin picks, instead of always publish + 24 hours.
- **Rules (`Deadlines.publishWindow`, BR-04 in the plan):**
  - `ON_TIME`, before the regular closeAt: unchanged (BR-03).
  - `LATE`, from the regular closeAt to 00:00 Monday of week N: the publish request must carry `closeAt`, after the publish time and no later than 00:00 Monday (exclusive, so the last save is Sunday 23:59:59); otherwise 400 on `closeAt`. The builder suggests publish + `registration.latePublishHours`, capped at that limit; the setting is now only the suggestion.
  - `IN_WEEK`, from 00:00 Monday of week N: closeAt = publish time, and the empty forecast snapshot is taken in the publish transaction (`ForecastService.ensureClosed`), so no registration can land in it. The week is `CLOSED` at once; the forecast export shows 0 and reconciliation runs as usual (every meal is a difference from the forecast). A `closeAt` in the request is ignored.
- **API:** `MenuWeekView.latePublish` is replaced by `publishWindow` (ON_TIME, LATE, IN_WEEK) and `latestCloseAt`. Both publish endpoints take an optional `closeAt`. `MyRegistrationWeekView` gains `noForecast`, so `/week` keeps the "Đăng ký dự trù" tab with an empty table and says why.
- **The menu-publish audit** records `publishWindow` instead of `latePublish`.
- **Not retroactive:** weeks already published keep their stored closeAt and snapshot.
- **Rejected:** keeping the 24-hour window for in-week publishes (registrations made in it would count as forecast, which is what the request rules out); treating Friday–Sunday publishes as in-week (the product owner chose 00:00 Monday as the boundary).

## Past weeks cannot be published (2026-11-04)

- **Problem:** after the in-week publish rule, publishing week 44's menu from week 45 was accepted as an in-week publish: an empty forecast and every day already locked, so the week was published but nobody could register, and it could not be edited any more (open-questions Q27).
- **Rule (`Deadlines.isWeekOver`, BR-04 in the plan):** a week can no longer be published once its last serving day has locked (`day.lockTime` on that day; Sunday for a week with no serving day). Both publish endpoints answer `409 WEEK_OVER` (new error code, Java and `packages/shared`); the save-and-publish endpoint checks before writing the draft. Saving a draft is still allowed.
- **API:** `MenuWeekView.weekOver`. The builder hides the publish button, the closeAt line and the late/in-week badges for such a week and shows a warning.
- **Known gap:** `weekOver` in the view is computed from the stored (or default) serving days; turning Saturday on in the builder only counts once the draft is saved.

## Fallback meal unit: register without a meal unit (CR 2026-11-04)

- **Request (product owner):** let employees register even when no meal unit ("đầu mối nhận cơm") is set for them; their meals gather at one place until the HC admin gives them a meal unit. Only a department with no canteen blocks registration, and the employee contacts the administration staff in charge of meals to set one.
- **Answers taken (product owner, 2026-11-04):**
  - The gathering place is an existing meal unit the HC admin picks, not a virtual unit.
  - It applies to employees with no meal unit and to employees whose meal unit lacks a floor. An employee whose department resolves no canteen still cannot register.
  - The menu stays the canteen of the employee's department (own meal unit's canteen first, else the nearest one at or above the employee).
  - When the employee gets a meal unit later, days not yet snapshotted follow the new meal unit; forecast lines already written keep the fallback (BR-64). Registrations store no meal unit, so this needs no migration of data.
- **Data:** `OrgUnit.isFallbackMealUnit` (V5): at most one per factory (partial unique index), only on a meal unit (check constraint).
- **Rule (`Mapping.resolveEmployeeMealAssignment`):** `EmployeeMealAssignment.mealUnitId` is now the unit the box goes to (own or fallback); `ownMealUnitId` is the nearest flagged node; `viaFallback` says the fallback applies. `MealStatus` still describes the employee's own mapping (NO_MEAL_UNIT / INVALID_MEAL_UNIT), so the "unassigned" list keeps showing them for the HC admin to fix. A fallback that is no longer a meal unit or resolves no floor is ignored (old behaviour). `OrgIndex` carries the fallback id, so every caller (forecast snapshot, menu, registrations, admin lists) picks it up without change.
- **API:** `PATCH /admin/org/units/{id}` takes `isFallbackMealUnit`. Setting it moves the fallback (the previous node is cleared, both audited as `orgUnit.mapping.updated`). It is refused with 400 on `isFallbackMealUnit` when the node is not a meal unit, or resolves no floor after the change. It needs no canteen: it takes the meals of every canteen (product owner, 2026-11-05, Q28). Unflagging the meal unit clears the fallback with it. `OrgUnitView.isFallbackMealUnit`; `EmployeeMappingView.canRegister` and `viaFallback` (its `mealUnitId`/`mealUnitName` stay the employee's own meal unit; floor and canteen are where the meals go).
- **Web:** `/admin/org` has a "Đầu mối nhận cơm tập trung" checkbox on every meal unit, a badge in the tree, and status lines that say when employees fall back to it. The "Chưa đăng ký cơm được" tab says per employee whether they can still order at the fallback. The employee's "cannot register" message now asks them to contact the administration staff to set their department's canteen.
- **Seed:** no fallback is set, so the seeded "unassigned" employees still show the old behaviour until the HC admin picks one (see `docs/demo-cr-2026-11-04.md`).
- **One place for every canteen (product owner, 2026-11-05, Q28):** unplaced meals gather at the one fallback whatever canteen (supplier) cooks them; all that matters is that the employee gets lunch. Each line keeps the employee's canteen, so each supplier still knows what it cooks, and the fallback's floor says where it is picked up. The fallback needs a floor but no canteen.
- **The fallback is a valid meal unit with a floor alone (2026-11-05):** a meal unit picked as fallback with a floor and no canteen was still shown as "Đầu mối thiếu nhà ăn" (red badge, "chưa đăng ký cơm được" status), because BR-63 validity asked for both. `Mapping.resolveMealUnitMapping` now counts the fallback valid with a floor (`OrgUnitView.mealUnitValid`), and the fallback's own employees are OK there with their department's canteen (`resolveEmployeeMealAssignment`), so they leave the "Chưa đăng ký cơm được" list. Those whose department has no canteen stay blocked. On `/admin/org` the fallback's canteen reads "Mọi nhà ăn" and its status says it needs no canteen.
- **Why the fallback checkbox can be refused (2026-11-05):** the 400 on `isFallbackMealUnit` (`noFloor`, `notMealUnit`) showed the generic "Dữ liệu chưa hợp lệ" and the checkbox stayed unticked, so the HC admin could not tell what was missing. `/admin/org` now names the reason (pick a floor first / answer "Có" first). An API older than this CR answers the same request with 400 "Nothing to update": restart the API after pulling the branch.
- **Rejected:** a virtual "Chưa phân đầu mối" unit per canteen (the product owner chose an existing meal unit); a fallback per canteen (Q28: one place for all).

## Merge main into P3 (2026-11-09)

- **Migration:** main's fallback meal unit took Flyway V5 (`V5__fallback_meal_unit.sql`), so the P3 attendance migration is now `V6__p3_attendance.sql`. A local database that already applied the old P3 V5 fails Flyway validation; reset it (`pnpm db:local` with a fresh data directory, then `pnpm db:seed`).
- **Open questions:** main's Q27 (past weeks) and Q28 (fallback for every canteen) keep their numbers; the branch's Q27 (how DMP exposes the manager's confirmation) is now **Q32** and Q28 (afternoon leave is no case) is now **Q33**, in code comments, tests, plan and docs.
- **Main's own red checks fixed in the merge:** `nav.test.ts` still expected the master-data screens in the "admin" group after main moved them to "masterdata" (it now checks both groups and the new order); `app-shell.tsx` had an unused `asideScrolled` after its shadow was commented out (renamed `_asideScrolled`).

## Date picker on /admin/today (2026-11-09)

- **Request:** the browser's `<input type="date">` looks different on every browser and does not match the rest of the UI.
- **Choice:** `components/ui/calendar.tsx` (shadcn/ui Calendar on `react-day-picker` v9, Vietnamese locale, weeks from Monday) and `components/ui/date-picker.tsx` (Popover + Calendar). The value stays a `YYYY-MM-DD` string; it shows as dd/MM/yyyy. The date is built from local fields, so there is no timezone shift, and no code reads the clock (the picker only builds a `Date` from a given string).
- **Used in:** `/admin/today` only; other screens pick days with their own buttons.
- **Rejected:** a hand-written calendar (more code to keep, no keyboard and screen-reader support); keeping the native input.

## CR 2026-11-09: week picker names the week being viewed

- **Request (product owner):** make clear which week the week picker shows; the current week reads "tuần hiện tại". (Opening every screen on the current week was considered and not done: menu, print and the registration progress tabs work on the coming week, and `/week` opens on the week open for registration, J1.)
- **Web:** `WeekNav` shows "Tuần 46 · tuần hiện tại", "· tuần sau" or "· tuần trước" when the viewed week is the current week, the next or the previous one; other weeks show only the number. Copy is in `common.weekRelative` (`vi.ts`).
- **API:** the current week comes from the server clock (fake time in dev and tests), never from the browser. `Deadlines.currentWeekStart(now)` (pure, in `meal-rules`); `currentWeekStart` is added to `GET /admin/menu/canteens`, `GET /admin/registrations/units` and every `MyWeekView` state (`GET/PUT /registrations/me/week`). `openapi.json` and `openapi.d.ts` regenerated.
- **No rule changed:** default weeks, deadlines and the "Về tuần sắp tới" link are as before. No new data, so no migration, no audit and nothing for `docs/security.md`.

## Phase 4 – Reconciliation, finalization, export (2026-11-10)

### Answers taken before building (product owner, 2026-11-10)

- **Finalization opens at `close.time` (08:30)**, never before the day's lock, so late check-ins (BR-32) can still restore meals until then. Earlier presses answer `409 TOO_EARLY`.
- **A day not finalized by `close.autoFinalizeAt` (new setting, default 12:00) is finalized by the system**, with no actor (`DayClose.autoFinalized`, audit `day.finalized` without an actor). The setting is the only new key (plan 6.4 had 17; `SettingKey`, `packages/shared/src/settings.ts`, `/admin/settings`).
- **After a held cutoff (BR-34) the HC admin may still finalize**; the confirm dialog says every meal will count and that a re-run can come first. The result records the cutoff outcome.
- **Employees see the effective count after an adjustment** on `/today` ("Đã chốt số", with "Đã điều chỉnh sau chốt: từ x thành y suất") and on `/history` (column "Sau chốt"), never the reason or the admin's name.

### Rules (`apps/api/meal-rules`, package `close`)

- `DayCloseRules`: `finalizeOpensAt` / `canFinalize` (BR-43), `autoFinalizeAt` / `isAutoFinalizeDue`, `isReminderDue` (08:45), `openForAdminChanges` (the "until finalization" windows of BR-24, BR-25, BR-33 end at finalization or at the auto-finalization time, whichever comes first), `presenceAtFinalization` (PROVISIONAL_ABSENT → ABSENT), `attendanceSyncAllowed` (v1.4: after finalization only until `close.adjustmentDeadline`), `adjustmentWindow` (BR-46).
- `Reconciliation`: Matched/Mismatched (BR-40), the BR-42 deviation ("more than" the threshold; a meal with no forecast deviates as soon as anyone eats it), effective = final + adjustments.
- `Adjustments.validate` (BR-46): reason required, caterer tick when any line adds, whole non-zero deltas, no duplicate line, the employee's canteen menu of day D, never below zero per employee and meal. Deltas are read as doubles, like registration quantities, so 1.5 is reported per line.
- `CountGrid` (BR-44): one block per canteen; rows are meal units sorted by floor, with the floor in its own column; columns are meals in menu order; total row and column. The supplementary file keeps only changed rows and columns.
- `RegistrationRules.adminDayWindow` and `AttendanceRules.isPollDue` / `canConfirmPresence` take the finalization state and its times; the P3 end-of-day bound (Q20, Q31) is gone.
- `DayCases` gains `LATE_DMP_CONFIRMATION` (a DMP confirmation first seen after finalization) and `LATE_CHECK_IN` (a check-in DMP returned only after finalization, for a cancelled employee).

### Data (Flyway V7)

- `DayClose` (one row per factory, day and session, written at finalization), `FinalEmployeeLine` (per employee and meal, with the meal unit, floor, canteen and cost center in effect, BR-64), `FinalCount` (their sum by unit × floor × canteen × meal), `Adjustment` (numbered 1, 2, … per day under the day lock, the number of its supplementary file) and `AdjustmentLine` (signed delta with the mapping in effect when written).
- The four snapshot and adjustment tables are write-once in the database, with V2's `reject_snapshot_change` trigger (rule 7).
- `DailyPresence.absentAt` (finalization made the cancellation final) and `lateCheckInAt` (first sync after finalization that saw a check-in for a cancelled employee).
- The canteen of a final line is the canteen of the menu the meal was taken from (as for `ForecastLine`), so each supplier still knows what it cooks when meals gather at the fallback meal unit (Q28).

### Finalization and jobs

- **`DayCloseService.finalizeDay`** first does what was due (forecast snapshot, BR-14 cancellations, a missed cutoff), then in one transaction takes the day's menu weeks `FOR UPDATE` (admin edits hold them `FOR SHARE`, so an edit lands before the snapshot or is refused after it) and the day's advisory lock (shared with attendance through `DayCloseStore.lockDay`), turns provisional cancellations into cancellations (audited per employee, `presence.cancelled`), writes the lines and counts and audits `day.finalized`.
- **`close-day` job, every minute:** finalizes serving days whose `close.autoFinalizeAt` has passed (last 7 days, Q35) and logs the 08:45 reminder. `/admin/today` and `/admin/reconciliation` catch up a missed run (plan 6.5). The reminder is a banner for HC admins (`DAY_NOT_FINALIZED`) from `close.reminderAt` until the day is finalized.
- **Attendance after finalization (v1.4):** the poll and the HC admin's re-run go on until `close.adjustmentDeadline` and only record: `ABSENT` stays, nothing is restored or audited as restored, and new check-ins or confirmations become cases. From the deadline the poll stops and the re-run answers `409 DAY_FINALIZED`. A finalized day never runs the cutoff again.
- **Every normal edit is refused once finalized** with `409 DAY_FINALIZED` (new error code, with `TOO_EARLY` and `ADJUSTMENT_CLOSED`): admin edits and extras, presence confirmation, the bulk grid; the employee's own edits were already locked at 08:00. `DayCloseStore.adminWindow` is the one place that reads the window.

### API

- `GET /api/admin/reconciliation?date&orgUnitId` (`reconciliation.view`, list scope): summary (forecast, actual, difference, cases, deviating meals; final, adjustments and effective once finalized), the per-meal table, the cases to review (the `/admin/today` rows that have cases, so both screens always agree), the attendance status, the finalization state and its times. Before finalization "actual" is the meals that count with presence applied; after, it is the final count.
- `POST /api/admin/reconciliation/finalize` (`day.finalize`), `GET /api/admin/reconciliation/export?date` (final file with the box-label sheet), `GET /api/admin/reconciliation/forecast?weekStart` and `/forecast/export` (`export.finalAndForecast`; the weekly forecast file needs a taken forecast).
- `GET /api/admin/adjustments?date`, `POST /api/admin/adjustments` (201), `GET /api/admin/adjustments/employees/{code}?date` (the form: final, adjusted and effective per meal) and `GET /api/admin/adjustments/{id}/export` (`adjustment.manage`). Validation errors list `{code, line}`.
- `/registrations/me/day` gains `closed` (final and effective count, meals, whether adjusted); `/history` rows gain `finalTotal`, `effectiveTotal` and `adjusted`; `/admin/today` gains `closed`.
- **OpenAPI:** a String with `@Schema(allowableValues)` that is also `@Nullable` makes springdoc drop the whole response schema (seen on `FinalizeResult`). Such a field uses its enum type instead (`CutoffOutcome`), which carries the values and the null.

### Files (BR-44, Apache POI)

- Final file: sheet "Chốt số dd-MM" (title, finalization time, total, then one block per canteen) and "Nhãn hộp cơm" (one label per meal unit with floor, canteen, date, counts and total).
- Weekly forecast file: one sheet per serving day ("T2 dd-MM"), from the stored `ForecastLine` mapping (BR-64).
- Supplementary file per adjustment: "Điều chỉnh n", only the changed cells, signed, with the reason.
- Text cells are strings, counts are numbers; Vietnamese text is plain UTF-8 in the workbook XML.

### Web

- `/admin/reconciliation` (now in the navigation): date and org filter, summary cards, finalize button with a confirm dialog (held-cutoff warning), final file download, the attendance sync panel of `/admin/today` (exported `SyncPanel`), and tabs "Theo món", "Cần xem xét", "Dự trù tuần" (HC: per-day totals and the file) and "Điều chỉnh" (HC, once finalized: list, files, and a dialog with the employee picker, a signed change per meal, the reason and the caterer tick). Dept admins see the first two tabs only.
- `/admin/today` says when and by whom the day was finalized; its edit and confirm buttons disappear through the API's window.
- Copy is in `vi.ts` (`reconciliation.*`, the two new case labels, the banner, the three error codes).

### Tests

- `DayCloseRulesTest`, `CountGridTest`, new cases in `DayCasesTest`; `AttendanceRulesTest` and `RegistrationRulesTest` now close the windows at 12:00 instead of midnight.
- `CloseTest` walks the P4 exit criteria with fake time (week 2029-04-02): reconciliation and its cases, finalization at 08:30 (and 409 at 08:15), every edit route refused, a late DMP confirmation and a late check-in that add nothing, the re-run until 10:30 and nothing after, the three files against `FinalCount`, adjustments (caterer tick, reason, below zero, effective count, supplementary file, the employee's view, 403 for a dept admin, 409 after 10:30), the 08:45 reminder and the 12:00 auto-finalization, finalization after a held cutoff, and 403 on every P4 route. `SecretsTest` reads the new endpoints. `MigrationTest` checks the V7 tables and triggers.
- `AttendanceTest.morningLeave` now reads `/admin/today` at 13:05 after the 12:00 auto-finalization, so it expects `CANCELLED_ABSENT`. `OrgTest.deactivated` now checks the latest org sync run, not the latest run of any type (CloseTest's failing attendance run in 2029 sorted last).
- Web: `reconciliation-screen.test.tsx`, a banner test, the nav list.

## CR 2026-11-11: one job per admin screen

The product owner asked whether `/admin/reconciliation` makes the other admin screens redundant. It does not: each screen is one step of the day (plan section 5) and one role. But they repeated data under different names, so they were tidied, and plan 4.1 changed with them.

| Screen | When | Job |
| --- | --- | --- |
| `/admin/registrations` | Before and right after closeAt | Progress, not registered, bulk entry; and (HC) the week's forecast file for the caterer |
| `/admin/today` | Day D, before 08:00 | Act on each person: confirm presence, edit meals, handle the cases to review |
| `/admin/reconciliation` | Day D, from 08:30 | Totals against the forecast, finalize, final file, adjustments |
| `/admin/reports` (P6) | Afterwards | Several days at once, read-only |

- **One name per figure.** The meals that count after presence are "Thực tế" on both day screens (it was "Suất tính" on `/admin/today`), and the BR-41 cases are "Cần xem xét" on both (the tab and the column were "Ngoại lệ" on `/admin/today`). The intro of each screen says when to use it and where the other job is.
- **Cases are handled in one place.** Each row of the "Cần xem xét" tab on `/admin/reconciliation` links to `/admin/today?date=D&q=CODE`, which opens on that day with the search filled. The admin-today page reads `date` (YYYY-MM-DD only) and `q` (trimmed, at most 50 characters) once, as the initial state; the employee code is not a secret.
- **The attendance sync is one line on `/admin/reconciliation`** (`SyncPanel compact`: last sync and cutoff outcome, red when failed or held, and the HC re-run); the full panel stays on `/admin/today`.
- **The weekly forecast moved to `/admin/registrations`** as the HC tab "Dự trù gửi NCC", driven by the screen's week picker (`ForecastSnapshotTab`). Reconciliation works one day at a time, and the forecast is a weekly figure taken at closeAt next to that week's progress. Only the screen moved: the API stays `GET /api/admin/reconciliation/forecast` and `/forecast/export` with `export.finalAndForecast`, so the OpenAPI files do not change. The "not taken" text no longer hardcodes "23:59 thứ Năm" (rule 3).
- **Day picker.** Every action of `/admin/reconciliation` belongs to day D (finalize from 08:30, adjust until 10:30, re-run until 10:30), so the screen opens on today and a past day is only for looking back and downloading its files again; a past day says so in a banner. Both day screens now use `DayNav` (back to today, previous / next day, the picker), which never goes past today by the server's clock (the picker limit itself came with PR #15).
- **For P6:** once `/admin/reports` lists days with their final and adjustment files, the past-day lookup moves there and `/admin/reconciliation` can drop the picker and show today only. Not done now (one phase per run).
- Tests: `reconciliation-screen.test.tsx` (case link, one-line sync, no forecast tab, past-day banner, no next day), `admin-today-screen.test.tsx` (day arrows, opening from a link), `forecast-snapshot-tab.test.tsx`.

## CR 2026-11-11: reconciliation layout

A design review of `/admin/reconciliation` with the product owner. Only the web changed; the API and the OpenAPI files did not.

- **The day's status comes first.** One card holds the state badge (Chưa chốt / Đã chốt), the one main action (Chốt số before; "Tải file chốt số" after, now a primary button because the file is what goes to the caterer), the day's milestones and the attendance sync line. The milestones (chốt chấm công, mở chốt, tự chốt or đã chốt, hạn điều chỉnh) come from the view's `Setting`-derived times and are ticked off with the server's `now`; a held cutoff shows a warning mark. A held cutoff is also said above the button, not only in the confirm dialog.
- **`SyncPanel compact` has no card of its own** and a quiet "Chạy lại đồng bộ" button; the reconciliation page hides it once a finalized day has passed `close.adjustmentDeadline`, where the API refuses the re-run (BR-32).
- **Header:** the intro is one line; the day picker and the unit filter sit on the title row. "Xử lý từng người ở trang Hôm nay" moved to the cases tab.
- **Totals without repeats.** Before finalization: Dự trù, Thực tế (with the difference and its percentage), Cần xem xét (people and `summary.deviatingMeals`, which the page did not use before; the card opens the cases tab). After: Dự trù, Đã chốt, Điều chỉnh, Hiệu lực (highlighted), Cần xem xét. "Thực tế" is no longer shown next to "Đã chốt": once closed they are the same number.
- **Meals by canteen.** The admins need each canteen's count, so the per-meal table is grouped by canteen with a subtotal row, plus a total row when there are several canteens. One status badge per meal (Khớp / Lệch / Vượt ngưỡng −10,6% / Không có dự trù); the threshold is said once above the table. After finalization the column is "Đã chốt", and the status column moved to the end so the numbers read in a row. A zero change is a muted dash.
- **Numbers:** a real minus sign (U+2212) and a Vietnamese decimal comma (`signed`, `signedPct`).
- **Cases tab:** name, then code and the full unit path below it (BR-61 asks for the full path); forecast → actual meals in one cell ("Không tính suất" replaces the strike-through); the most urgent rows first; filter chips per case with counts; the link to `/admin/today` is an icon with a tooltip. Badges use three tiers (red, amber, grey), a display choice logged as Q37.
- **Adjustments tab:** a table (number, time and author, employee and change, reason, total, caterer, file) with the deadline and "Thêm điều chỉnh" above it. The dialog sets each meal's new count with the `QuantityStepper` (so never below zero) and sends new − current, shows "Hiện có 1 → 3 (+2)", takes the reason in a textarea, and asks for the caterer's confirmation only when a meal is added.
- **Copy:** "(BR-34)" removed from the two held-cutoff texts that people read (`adminToday.sync.cutoff.HELD_*`).
- **Not done:** a card list for the per-meal table on phones; the admins work on desktop, so the table keeps its sideways scroll.
- Tests: `reconciliation-screen.test.tsx` (one badge and the threshold line, the difference with its percentage, forecast → actual, canteen subtotals and total, case order, grey tier and filter, held cutoff before the click, re-run hidden after the deadline, the adjustment dialog's deltas and caterer tick, number formatting).

## Deployment: Kubernetes, GitHub Actions and Argo CD (2026-12-10)

Both repositories deploy to the company UAT cluster as Docker images through GitOps: GitHub Actions builds and pushes the image, then commits its tag into a Kustomize overlay; Argo CD applies the overlay. Full guide: `k8s/README.md` of each repository (the backend's holds the open questions for the platform team).

- **Layout copied from the PLC frontend:** `k8s/base`, `k8s/overlays/{local,uat,prod}`, `k8s/argocd`. Both apps share the namespace `meal-uat`, so the web reaches the API at `meal-api-service:3001`.
- **UAT follows main:** neither repository has a develop branch. A push to main releases `uat-<sha7>`; a `v*` tag on main releases `prod-<tag>` into the production overlay, which Argo CD syncs only by hand. Production is a placeholder until its details exist.
- **Self-hosted runner for releases:** the registry (192.168.5.28:5000, plain HTTP) is a LAN address. Pull-request checks stay on GitHub-hosted runners.
- **Same-origin `/api` kept:** the meal-web pod runs Next.js and nginx (`docker/nginx.conf`, as a ConfigMap) side by side, like Docker Compose. One web image for every environment (no `NEXT_PUBLIC_*`).
- **TLS ends at the company proxy (192.168.1.69).** nginx now passes on the incoming `X-Forwarded-Proto`/`X-Forwarded-Host` and falls back to its own values without a proxy, so the API sees https. nginx listens on 8080 so it can run as non-root; Compose maps `NGINX_PORT` to 8080.
- **Probes:** the API's readiness is `GET /api/health` (it runs `SELECT 1`), liveness only checks the port, so a database outage stops traffic without restarting the API; a startup probe allows 5 minutes for the JVM and Flyway.
- **Exposure on 192.168.5.28:8010/8011** is a LoadBalancer Service per app in the UAT overlay, kept apart from the ClusterIP Service, until the platform team says how the cluster publishes ports.
- **UAT keeps `DMP_MODE=mock`** until the DMP service account, URL and company code exist (Q1); with `NODE_ENV=production` the seed does not run, so UAT data needs a bootstrap decision (open question in `k8s/README.md`).

## Deployment: CI/CD moves into the cluster (2026-12-11)

GitHub Actions is removed from both repositories. Tests, image builds and releases run inside the UAT cluster with Argo Workflows (`k8s/ci`, deployed by the Argo CD apps `meal-api-ci` and `meal-web-ci`), so the source can move to another Git host by changing a URL and a token. This replaces the "GitHub Actions" and "self-hosted runner" points of the section above; the GitOps flow (a commit of the image tag into `k8s/overlays/uat`, applied by Argo CD) is unchanged.

- **Argo Workflows, not Argo CD:** Argo CD only applies manifests; it cannot build. Argo Workflows is the same project family, with a UI for runs and logs. Tekton was the alternative.
- **Polling, not webhooks:** the cluster is on the company LAN, so a Git host's webhook could not reach it without a public endpoint. A CronWorkflow runs the pipeline every 3 minutes; a run with nothing new is one short pod.
- **Stateless and idempotent:** the plan step takes the newest commit of main that changes the image (`k8s/`, `docs/`, Markdown and `.github` ignored), builds only if `uat-<sha7>` is missing from the registry, and deploys only if the overlay does not name it. The overlay commit therefore never triggers a build, and a failed run is simply retried by the next poll.
- **BuildKit rootless** builds without a Docker daemon or privileged pods; it needs seccomp and AppArmor unconfined. Its layer cache lives in the registry (tag `buildcache`).
- **No pull-request checks:** tests run after the merge, before the image is built; a failing test stops the release. Developers run the checks locally before merging.
- **Production releases** (the former `v*` tags) are not built by the pipeline yet; production is still a placeholder.
- **Checked on kind** (Argo Workflows v4.1.7, Gitea as the Git host, a local plain-HTTP registry): the full API pipeline (tests ~6 min, build ~6 min on a cold cache, overlay commit), a no-op run, and a docs-only commit that built nothing.

## CR 2026-12-15: sign-in with a login QR

Ported from plc-frontend's "scan QR to log in", with a different security model. In PLC the QR holds the plain employee code and the backend signs that person in with no secret, so anyone who knows or prints a colleague's code becomes them. Here the app issues a signed QR.

### Answers taken before building (product owner, 2026-12-15)

- **The QR is issued by this app**, not the employee code already on badges.
- **Issued by both** the employee (account menu → "Mã QR đăng nhập") and dept/HC admins for employees in their scope (`/admin/employees` → row menu → "Mã QR đăng nhập", with "In thẻ").
- **Revoked by a reissue or when the employee leaves.** No expiry.
- **A QR session has the person's full roles**, admins included. Superseded by CR 2026-12-25: employee role only, on every device.
- **Laptops use a USB scanner only** (keyboard mode); phones and tablets use the camera.

### Design

- **QR text:** 42 digits = 12-digit random `qrKeyId` + 30 digits of HMAC-SHA256(key, "meal-login-qr|v1|keyId|employeeId") (`LoginQrCodec`). Digits only, because a keyboard-mode scanner types the QR and Vietnamese input methods (Telex, VNI) rewrite letters and the digits after vowels; the length tells a QR from an employee code. The app can show the same QR again, and only the key id is stored.
- **Key:** `QR_SIGNING_KEY` (optional, at least 32 characters); unset, a key derived from `SESSION_SECRET`, so existing deployments need no new secret. Rotating it revokes every QR.
- **Data (Flyway V8):** `Employee.qrKeyId` (unique) and `qrIssuedAt`; `AuthMethod` gains `QR`. The forced PIN change applies to PIN sessions only, so a QR session is not held up by it.
- **API:** `POST /api/auth/qr/login` (public, body `qrText`; `401 QR_INVALID` for anything wrong: shape, signature, revoked, left); `GET`/`POST /api/auth/qr` (own QR, issue or reissue); `GET`/`POST /api/employees/{code}/qr` (matrix row "Reset PIN", employee scope; issuing for a leaver is `409 INVALID_STATE`). Audit: `auth.qr.issued`, `employee.qr.issued` (optional reason), `employee.qr.viewed`; times only.
- **Web:** `/login` listens for a scanner burst anywhere (`useKeyboardWedgeScanner`: keys under 60 ms apart forming 42 digits, then Enter or Tab; timed with event timestamps, not the clock) and clears what the burst typed into a focused field. On touch devices (`pointer: coarse`) an outline "Quét mã QR" button opens the camera (`html5-qrcode`, loaded on demand, the library plc-frontend uses); laptops (`pointer: fine`, at least 1024 px wide) show an outline option "Đăng nhập với mã QR (dùng máy quét)" next to the SSO button instead (product owner, 2026-12-17): it starts nothing, since the page always listens, so a click only explains it; during a scanner sign-in it shows a spinner and "Đang đăng nhập bằng mã QR…" in place of the status banner. The PIN form keeps the one primary button. `LoginQrDialog` draws the QR with `qrcode` and offers "Tải ảnh" (own) or "In thẻ" (admin: a badge-sized card printed through a hidden frame); "Cấp mã mới" asks first because the printed card stops working.

### Tests

`LoginQrCodecTest`, `LoginQrFlowTest`, `AccessControlTest` "login QR", `AppPropertiesTest`, `SecretsTest`, `MigrationTest`; web `src/components/login-qr.test.tsx`. Demo: `docs/demo-cr-2026-12-15-login-qr.md`.

## CR 2026-12-25: "Đặt cơm" for shared tablets and laptops

Each department or work unit has its own tablet (Android, with a USB scanner that types the QR and sends Enter); workers also register on shared laptops. The aim: a factory worker registers their meals alone, with little to read.

### Answers taken before building (product owner, 2026-12-25)

- **A QR scan never opens an admin screen, on any device.** A QR session has the employee role only, enforced by the API. Admins use SSO or their PIN for admin work.
- **Idle sign-out after 120 seconds; the success screen stays 8 seconds.** Both are settings the HC admin can change (`session.sharedIdleSeconds`, 30–3600; `session.sharedSuccessSeconds`, 3–60).
- **Every employee signs out by itself, however they sign in** (product owner, 2026-12-25, replacing "PIN and SSO sessions do not sign out by themselves"): a QR session, and a PIN or SSO session of an employee without an admin role, end after the idle limit and after the success screen. Sessions with an admin role keep the fixed lifetime (`SESSION_TTL_HOURS`).
- **Today and the week are one screen**, "Đặt cơm" (`/meals`); `/today` and `/week` redirect there. `/team` stays a page of its own (colleagues' lunch today).
- **Choosing a dish never moves to the next day**: the person may add portions or another dish on the same day.
- **No "one meal a day" default**: several dishes and several portions a day (BR-20, unchanged).
- **No food photos**: type colour, type name and dish name.

### Design

- **API:** `PrincipalService.load` gives a QR session the `EMPLOYEE` role alone. `SessionUser.signedInWithQr` says it is one; `SessionUser.autoSignOut` (`idleSeconds`, `successSeconds`) is set for every idle-limited session. `SessionService.create` limits a session when it is a QR session or the employee holds no active role assignment; `AuthSession.idleSeconds` (Flyway V9) holds the factory's idle limit when the session is made; `SessionService.findActive` moves `expiresAt` to now + idle + 60 s on each request (written only when it moves by 15 s or more), and the QR cookie has no Max-Age. `POST /api/auth/activity` (204) is the web's heartbeat, every 30 s at most while the person uses the screen; the 60 s grace covers that spacing, and the web signs out at exactly the idle limit.
- **Web shell:** every session that holds the employee role only gets `EmployeeShell`: the person's name and code, three large tabs (Đặt cơm · Đơn vị của tôi · Lịch sử) and "Xong", which signs out. No sidebar. That is always a QR session, and also an employee signed in with the PIN or SSO (product owner, 2026-12-25), so a worker sees the same screen however they sign in; a PIN or SSO session there also has "Mã QR đăng nhập". Sessions with an admin role keep the sidebar (`usesEmployeeShell`). Every session in this frame signs out by itself (see the API bullet); a role granted during a session takes effect at the next sign-in. `ScreenGuard` sends it to `/meals` from any screen its role cannot see. Every signed-in screen (`SessionControlsProvider`) listens for a scanned login QR: the same person keeps their screen; another person is signed in and starts on `/meals`. In the last 15 seconds before an idle sign-out a full-screen warning counts down; any touch keeps the session. `UnsavedChangesProvider` asks before the menu, the week buttons or "Xong" drop unsaved choices, and the browser asks before closing the tab.
- **"Đặt cơm":**
  - a "Hôm nay" card on top: the meals, "đổi được đến 08:00 · còn …", check-in, leave, the finalized count, and "Đổi món hôm nay";
  - the week: "Tuần này / Tuần sau" and a strip of days, each showing saved with its portions, not saved, nothing ordered, locked, or a dish to choose again (BR-14);
  - the selected day's dishes as large tiles: a tap orders one portion, − / + change it (buttons only, no number field), "Không đặt cơm" clears the day;
  - a sticky bar with "n ngày chưa lưu", "Hoàn tác" and "Xem lại & lưu", which opens a review of the changed days (Mới / Đổi / Bỏ) and one "Xác nhận đặt cơm". It uses the existing week PUT; the success screen lists the days in `changedDays`.
  - After `409 DAY_LOCKED` the week is reloaded and the days still open keep the person's choices (`rebaseDraft`).
  - The forecast snapshot (BR-07) moved behind a "Dự trù đã chốt" link: a side sheet with one card per day listing the dishes and portions, like the review and success screens (the former six-column table did not fit a side sheet); the per-dish "(+1)" difference is no longer shown to employees.
- **Other screens:** `/team` groups colleagues by dish with portions and names, and lists those not eating last (BR-27 unchanged). `/history` shows cards grouped by week. `/login` is unchanged: the form already offers the scanner option, so a separate "scan your badge" block was dropped as redundant (product owner, 2026-12-25).
- **Scanner:** `useKeyboardWedgeScanner` also swallows the keys of a digit burst from the 8th key on, so a scan that lands in a focused field leaves at most 7 digits there; a 6-digit PIN typed fast is never affected.
- **Type scale:** the employee screens use the app's scale (page title `text-xl` through `CardTitle`, section headings `text-base`, body `text-sm`, details `text-xs`); only the touch targets are larger (44 px buttons, tiles from 112 px).
- **Removed:** `today-screen.tsx`, `week-registration-screen.tsx`, `forecast-week-table.tsx` and `DayMeals`. Admin screens keep `QuantityStepper`.

### Tests

API: `LoginQrFlowTest` (employee role only, PIN keeps roles, idle end, heartbeat, setting), `AccessControlTest` "403 on every admin route in a QR session", `SettingKeyTest`, `MigrationTest`. Web: `meals-screen.test.tsx`, `shared-session.test.tsx`, `registration-draft.test.ts`. Demo: `docs/demo-cr-2026-12-25-shared-tablet.md`.
