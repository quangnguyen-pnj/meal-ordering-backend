# Demo: sign-in with a login QR (CR 2026-12-15)

Setup: `pnpm db:local`, `pnpm db:seed`, `pnpm dev` (API), and `pnpm dev` in meal-ordering-frontend. Optional: `QR_SIGNING_KEY` in `.env` (unset, it is derived from `SESSION_SECRET`).

## 1. An employee makes their own QR

1. Sign in as PNJP000001 with the PIN. Account menu (top right; on a phone, the QR icon at the foot of the menu) → "Mã QR đăng nhập".
2. The dialog says there is no QR yet. "Tạo mã QR" shows the QR with the name, code and issue time; "Tải ảnh" saves `ma-qr-dang-nhap-PNJP000001.png`.
3. Close and reopen: the same QR is shown (only its id is stored, so it can be shown again).

## 2. Sign in with it

- **Laptop with a USB scanner (keyboard mode):** sign out, stay on `/login` without clicking anything, scan the QR (from a phone screen or a print). The option "Đăng nhập với mã QR (dùng máy quét)" turns into a spinner with "Đang đăng nhập bằng mã QR…", then the page lands on `/today`. Laptops show that option and no camera button; clicking it only explains that a scan is enough.
- **Phone or tablet:** `/login` → "Quét mã QR" opens the rear camera; point it at the QR. If camera access is refused, the dialog says how to allow it and offers "Thử lại".
- Typing the 42 digits by hand at normal speed does nothing.

## 3. Reissuing revokes the old QR

1. Signed in, "Mã QR đăng nhập" → "Cấp mã mới" → confirm. A toast says a new QR was issued.
2. Sign out and scan the old QR: "Mã QR không hợp lệ hoặc đã được cấp lại…". The new one works.

## 4. An admin prints a badge

1. Sign in as the dept admin PNJP000002. `/admin/employees`, a row's "…" → "Mã QR đăng nhập". "In thẻ" prints a badge-sized card (QR, name, code). "Cấp mã mới" is for a lost badge.
2. A dept admin only reaches their units: the same call for an employee of another workshop answers 403 (automated).
3. `AuditLog` holds `employee.qr.viewed` and `employee.qr.issued` with times and the optional reason, never the QR.

## 5. Full roles, leavers refused

- Issue a QR for the HC admin (PNJP000003) and sign in with it: the admin screens are there.
- Set an employee to `LEFT` in the database: their QR is refused, and "Cấp mã mới" for them says the action is no longer valid.

Automated: `LoginQrFlowTest`, `LoginQrCodecTest`, `AccessControlTest` "login QR", `AppPropertiesTest`, `SecretsTest`; web `src/components/login-qr.test.tsx`.
