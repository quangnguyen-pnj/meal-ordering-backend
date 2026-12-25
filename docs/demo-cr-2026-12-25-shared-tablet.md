# Demo: "Đặt cơm" on a unit's shared tablet or laptop (CR 2026-12-25)

Setup: `pnpm db:local`, `pnpm db:seed`, `pnpm dev` (API, applies Flyway V9), and `pnpm dev` in meal-ordering-frontend. Make a login QR for PNJP000001 and one for the HC admin PNJP000003 as in `docs/demo-cr-2026-12-15-login-qr.md` (account menu → "Mã QR đăng nhập" → "Tải ảnh"). Use a USB scanner in keyboard mode, or a tablet's camera ("Quét mã QR").

## 1. Scan to start

1. Open `/login` on a tablet (768 × 1024) or a laptop.
2. Scan PNJP000001's QR without clicking anything. The page lands on "Đặt cơm" (`/meals`).
3. The top bar shows the name and code, three tabs (Đặt cơm · Đơn vị của tôi · Lịch sử) and "Xong". There is no sidebar and no admin menu.

## 2. Register several dishes on one day

1. "Hôm nay" sits on top: today's meals, "đổi được đến 08:00 · còn …", the check-in state, or "Hôm nay không phục vụ cơm trưa".
2. Under "Đăng ký suất ăn", pick "Tuần sau". Each day of the strip says "Chưa đặt".
3. On Monday, tap a Mặn tile: it turns orange with a check and "− 1 suất +". Tap + once ("2 suất"), then tap the Chay tile ("1 suất"). The day stays on Monday (choosing never moves to the next day); the strip says "Chưa lưu" and the bar "1 ngày chưa lưu".
4. Tap "Không đặt cơm" on another day after choosing there: that day is cleared.
5. "Xem lại & lưu" lists only the changed days, tagged Mới / Đổi / Bỏ. "Xác nhận đặt cơm" saves. While it saves the button is disabled, so a second tap does nothing.
6. The success screen shows the saved days and "Tự đăng xuất sau 8 giây". Wait: the page returns to `/login`. Or press "Đặt tiếp" to stay, or "Xong" to leave now.

## 3. Idle sign-out

1. Scan again, change a day, and leave the tablet alone.
2. After 105 seconds a full-screen warning counts down from 15 ("Các thay đổi chưa lưu sẽ mất."). A touch keeps the session; otherwise it signs out at 120 seconds.
3. `/admin/settings` (HC admin, signed in with SSO or PIN) → "Máy dùng chung (đăng nhập bằng mã QR)": change the two durations (30–3600 s and 3–60 s); new QR sessions use them.

## 3b. The same for a PIN or SSO sign-in

1. Sign out, then sign in as PNJP000001 with the PIN. The screen is the same as after a scan (tabs on top, "Xong"), with an extra "Mã QR đăng nhập" button.
2. Save a day: the success screen signs out after 8 seconds. Leave the screen alone: the warning appears after 105 seconds and the sign-out at 120.
3. Sign in as the dept admin PNJP000002 with the PIN: the sidebar is there, and the session does not sign out by itself.

## 4. A QR never opens an admin screen

1. Scan the HC admin's QR. The same employee frame appears, without admin tabs.
2. Type `/admin/settings` in the address bar: the page goes back to `/meals`. Any admin API call answers 403 (automated: `AccessControlTest` "403 on every admin route in a QR session").
3. Sign in as the same HC admin with the PIN: the sidebar and admin screens are there as before.

## 5. Hand over by scanning

1. While PNJP000001 is signed in, scan another employee's QR: a toast says "Đã chuyển sang …" and "Đặt cơm" shows the new person.
2. Scan PNJP000001's own QR again: "Bạn đang đăng nhập." and their unsaved choices stay.

## 6. Other screens

- "Đơn vị của tôi" groups colleagues by dish, with portions and names; those not eating come last. Search still works.
- "Lịch sử" shows cards per day, grouped by week.
- "Dự trù đã chốt" (after Thursday's close) opens a side sheet with one card per day: the dishes and portions forecast at the close, and the total.
- `/today` and `/week` redirect to `/meals`.

## Android tablets

With a USB scanner plugged in, Android may hide the on-screen keyboard, so typing a PIN on that tablet can fail. Turn on "Show virtual keyboard" (Settings → System → Keyboard → Physical keyboard), or sign in with the badge.

Automated: API `LoginQrFlowTest`, `AccessControlTest`, `SettingKeyTest`, `MigrationTest`; web `meals-screen.test.tsx`, `shared-session.test.tsx`, `registration-draft.test.ts`, `login-qr.test.tsx`.
