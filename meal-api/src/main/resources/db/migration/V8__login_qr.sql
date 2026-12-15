-- Change request 2026-12-15: sign-in with a login QR issued by this app (docs/decisions.md).
-- The QR holds qrKeyId followed by an HMAC of (qrKeyId, employee id) made with QR_SIGNING_KEY, so
-- the database never holds a usable QR and the app can show the same QR again.
--   qrKeyId:    random 12-digit id of the employee's current QR; null until one is issued.
--               Reissuing replaces it, which revokes the previous QR.
--   qrIssuedAt: when the current QR was issued (UTC).

ALTER TYPE "AuthMethod" ADD VALUE IF NOT EXISTS 'QR';

ALTER TABLE "Employee" ADD COLUMN "qrKeyId" TEXT;
ALTER TABLE "Employee" ADD COLUMN "qrIssuedAt" TIMESTAMP(3);
ALTER TABLE "Employee" ADD CONSTRAINT "Employee_qr_check"
    CHECK (("qrKeyId" IS NULL) = ("qrIssuedAt" IS NULL));
CREATE UNIQUE INDEX "Employee_qrKeyId_key" ON "Employee"("qrKeyId");
