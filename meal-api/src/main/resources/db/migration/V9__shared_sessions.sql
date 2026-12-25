-- Change request 2026-12-25: a session signed in with a login QR is a shared-device session
-- (docs/decisions.md). It has the employee role only, and it ends when idle.
--   idleSeconds: the factory's session.sharedIdleSeconds when the session was made; null for PIN
--                and SSO sessions, which keep their fixed lifetime. Each request moves expiresAt
--                to now + idleSeconds + a grace period (SessionService).

ALTER TABLE "AuthSession" ADD COLUMN "idleSeconds" INTEGER;
ALTER TABLE "AuthSession" ADD CONSTRAINT "AuthSession_idleSeconds_check"
    CHECK ("idleSeconds" IS NULL OR "idleSeconds" > 0);
