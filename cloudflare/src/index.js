const json = (data, status = 200) => new Response(JSON.stringify(data), {
  status,
  headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" }
});

function b64url(input) {
  const bytes = typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}

async function sha256(value) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map(x => x.toString(16).padStart(2, "0")).join("");
}

async function googleAccessToken(env) {
  const account = JSON.parse(env.GOOGLE_SERVICE_ACCOUNT_JSON);
  const now = Math.floor(Date.now() / 1000);
  const header = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claims = b64url(JSON.stringify({
    iss: account.client_email,
    scope: "https://www.googleapis.com/auth/androidpublisher",
    aud: "https://oauth2.googleapis.com/token",
    iat: now,
    exp: now + 3600
  }));
  const unsigned = header + "." + claims;
  const pem = account.private_key.replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g, "");
  const keyBytes = Uint8Array.from(atob(pem), c => c.charCodeAt(0));
  const key = await crypto.subtle.importKey(
    "pkcs8", keyBytes, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]
  );
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(unsigned));
  const assertion = unsigned + "." + b64url(new Uint8Array(signature));
  const response = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion
    })
  });
  const result = await response.json();
  if (!response.ok || !result.access_token) throw new Error("Google OAuth token request failed");
  return result.access_token;
}

async function verifyGooglePurchase(env, token) {
  const accessToken = await googleAccessToken(env);
  const url = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" +
    encodeURIComponent(env.APP_PACKAGE_NAME) + "/purchases/products/" +
    encodeURIComponent(env.PRODUCT_ID) + "/tokens/" + encodeURIComponent(token);
  const response = await fetch(url, { headers: { authorization: "Bearer " + accessToken } });
  const data = await response.json();
  if (!response.ok || data.purchaseState !== 0) {
    throw new Error("Google Play purchase is not valid");
  }
  return data;
}

function validDeviceId(value) {
  return typeof value === "string" && /^[A-Za-z0-9_-]{24,128}$/.test(value);
}

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") return new Response(null, {
      status: 204,
      headers: {
        "access-control-allow-origin": "*",
        "access-control-allow-methods": "POST, OPTIONS",
        "access-control-allow-headers": "content-type, x-transfer-secret",
        "access-control-max-age": "86400"
      }
    });

    const url = new URL(request.url);
    if (request.method !== "POST") return json({ ok: false, error: "method_not_allowed" }, 405);

    let body;
    try { body = await request.json(); } catch { return json({ ok: false, error: "invalid_json" }, 400); }

    try {
      if (url.pathname === "/v1/activate" || url.pathname === "/v1/status") {
        const { purchaseToken, deviceId } = body || {};
        if (typeof purchaseToken !== "string" || purchaseToken.length < 20 || purchaseToken.length > 4096 ||
            !validDeviceId(deviceId)) {
          return json({ ok: false, error: "invalid_request" }, 400);
        }
        const purchase = await verifyGooglePurchase(env, purchaseToken);
        const tokenHash = await sha256(purchaseToken);
        const existing = await env.DB.prepare(
          "SELECT device_id, status, transfer_used FROM pro_licenses WHERE purchase_token_hash = ?"
        ).bind(tokenHash).first();

        if (!existing) {
          if (url.pathname === "/v1/status") return json({ ok: true, entitled: false, reason: "not_registered" });
          await env.DB.prepare(
            "INSERT OR IGNORE INTO pro_licenses (purchase_token_hash, product_id, order_id, device_id) VALUES (?, ?, ?, ?)"
          ).bind(tokenHash, env.PRODUCT_ID, purchase.orderId || null, deviceId).run();
        }

        const license = await env.DB.prepare(
          "SELECT device_id, status, transfer_used FROM pro_licenses WHERE purchase_token_hash = ?"
        ).bind(tokenHash).first();

        const entitled = !!license && license.status === "active" && license.device_id === deviceId;
        if (!entitled && license?.status === "active" && license.device_id !== deviceId) {
          return json({
            ok: true, entitled: false, reason: "bound_to_another_device",
            transferAvailable: license.transfer_used === 0
          }, 200);
        }
        return json({ ok: true, entitled, reason: entitled ? "active" : "not_registered" });
      }

      if (url.pathname === "/v1/transfer") {
        if (!env.ADMIN_TRANSFER_SECRET ||
            request.headers.get("x-transfer-secret") !== env.ADMIN_TRANSFER_SECRET) {
          return json({ ok: false, error: "unauthorized" }, 401);
        }
        const { purchaseToken, newDeviceId } = body || {};
        if (typeof purchaseToken !== "string" || purchaseToken.length < 20 ||
            !validDeviceId(newDeviceId)) return json({ ok: false, error: "invalid_request" }, 400);
        await verifyGooglePurchase(env, purchaseToken);
        const tokenHash = await sha256(purchaseToken);
        const result = await env.DB.prepare(
          "UPDATE pro_licenses SET device_id = ?, transfer_used = 1, updated_at = strftime('%Y-%m-%dT%H:%M:%fZ','now') " +
          "WHERE purchase_token_hash = ? AND status = 'active' AND transfer_used = 0"
        ).bind(newDeviceId, tokenHash).run();
        if (!result.meta.changes) return json({ ok: false, error: "transfer_unavailable_or_already_used" }, 409);
        return json({ ok: true, transferred: true });
      }

      return json({ ok: false, error: "not_found" }, 404);
    } catch (error) {
      return json({ ok: false, error: "verification_failed", message: error.message }, 502);
    }
  }
};
