# QR Scanner Lifetime Pro licensing (Cloudflare)

This folder is the server-side foundation for binding the one-time Lifetime Pro purchase to one device. It uses Cloudflare Workers + D1 only; it does not use Supabase.

## Important current state

The Worker is a scaffold and is **not deployed**. The Android app is not yet connected to it, so the existing app purchase flow is unchanged until the client integration and Cloudflare setup are completed. Do not advertise one-phone enforcement as active yet.

## 1. Create the D1 database

From the `cloudflare/` directory with Wrangler installed and authenticated:

```sh
wrangler d1 create qr-scanner-pro
```

Copy the returned database ID into `wrangler.toml` in place of `REPLACE_WITH_D1_DATABASE_ID`, then run:

```sh
wrangler d1 execute qr-scanner-pro --remote --file=./schema.sql
```

## 2. Configure Google Play server verification

Create a Google Cloud service account, grant it access to the app in Play Console, and enable the Google Play Android Developer API. Keep the service-account JSON private.

```sh
wrangler secret put GOOGLE_SERVICE_ACCOUNT_JSON
wrangler secret put ADMIN_TRANSFER_SECRET
```

Paste the complete service-account JSON only into the secure Wrangler prompt. Make a long random transfer secret and store it securely. Never put either secret in Android code, GitHub source, or a public issue.

## 3. Deploy

```sh
wrangler deploy
```

The Worker uses these routes (POST JSON):
- `/v1/activate`: verifies the purchase token with Google Play and binds the first device.
- `/v1/status`: verifies the token and reports whether this device is the registered device.
- `/v1/transfer`: owner/admin-only transfer using the secret header. It permits one transfer per purchase.

Request shape for activate/status:
```json
{ "purchaseToken": "Google Play purchase token", "deviceId": "stable random app-install ID" }
```

Transfer request uses `newDeviceId` and header `x-transfer-secret`.

## Device-binding notes

- Google Play still records the in-app product as owned by the buyer's Google account. This Worker adds an EarnPlayApps device license on top; it does not alter Google Play ownership.
- A stable random ID stored in app-private preferences is privacy-friendlier than collecting hardware identifiers, but clearing app data/reinstalling can create a new ID. The one-transfer process is therefore intentionally controlled by the owner.
- This scaffold does not yet include Play Integrity attestation. Before treating it as strong anti-tamper protection, add Play Integrity verification and connect the Android app to these routes.
- The Android app must not set `pro_entitled=true` merely because BillingClient returns a purchase. It should only enable Pro after this Worker confirms `entitled: true`.
- The first activation wins. A purchase restored on a second phone will be denied until an authorized one-time transfer is performed.
- D1 and Workers have plan limits; free-tier availability/quotas can change. No permanent zero-cost guarantee is made.

## Before public release

1. Integrate the Android client with the deployed Worker and persist a generated app-install ID.
2. Test purchase, same-device restore, second-device denial, one transfer, and denied second transfer using Play license testers.
3. Update Terms of Use and in-app copy to explain one-device binding and the single transfer policy.
4. Add Play Integrity attestation and rate limiting before claiming strong device protection.
