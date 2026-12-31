// Email OTP login. Deploy with the name: otp-auth   ("Verify JWT" OFF)
// Secret needed: OTP_API_KEY  (your sk_... key). It stays on the server, never in the app.
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const OTP_BASE = "https://otp-service.netlify.app/api/v1/otp";
const EMAIL = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;

const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

// Ties a verification_id to the email it was sent to, so it cannot be used for another email.
async function sign(secret: string, text: string) {
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey("raw", enc.encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const mac = await crypto.subtle.sign("HMAC", key, enc.encode(text));
  return Array.from(new Uint8Array(mac), (b) => b.toString(16).padStart(2, "0")).join("");
}

// Premium bought as a guest moves to the email account.
// deno-lint-ignore no-explicit-any
async function moveGuest(admin: any, guestToken: unknown, userId: string) {
  if (typeof guestToken !== "string" || !guestToken) return;
  const { data } = await admin.auth.getUser(guestToken);
  const guest = data?.user;
  if (!guest?.is_anonymous || guest.id === userId) return;

  const { data: rows, error } = await admin.from("entitlements").select("*").in("user_id", [guest.id, userId]);
  if (error) throw error;
  // deno-lint-ignore no-explicit-any
  const old = rows?.find((r: any) => r.user_id === guest.id);
  if (old) {
    // deno-lint-ignore no-explicit-any
    const cur = rows.find((r: any) => r.user_id === userId);
    const lifetime = old.is_lifetime || !!cur?.is_lifetime;
    const latest = Math.max(Date.parse(old.expires_at ?? "") || 0, Date.parse(cur?.expires_at ?? "") || 0);
    const saved = await admin.from("entitlements").upsert({
      user_id: userId,
      is_lifetime: lifetime,
      expires_at: lifetime || !latest ? null : new Date(latest).toISOString(),
    });
    if (saved.error) throw saved.error;
    await admin.from("entitlements").delete().eq("user_id", guest.id);
  }
  await admin.from("payment_orders").update({ user_id: userId }).eq("user_id", guest.id);
}

Deno.serve(async (req: Request): Promise<Response> => {
  if (req.method !== "POST") return json({ error: "Method not allowed" }, 405);
  const url = Deno.env.get("SUPABASE_URL");
  const service = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  const otpKey = Deno.env.get("OTP_API_KEY");
  if (!url || !service || !otpKey) return json({ error: "Login server is not set up yet" }, 500);

  try {
    const body = await req.json().catch(() => null);
    const action = body?.action;
    const email = String(body?.email ?? "").trim().toLowerCase();
    if (!["send", "resend", "verify"].includes(action) || !EMAIL.test(email)) {
      return json({ error: "Enter a valid email address" }, 400);
    }
    const ticketOk = async () =>
      body.ticket === await sign(service, `${body.verification_id}|${email}`);

    const payload: Record<string, string> = { email };
    if (action === "verify") {
      if (!await ticketOk()) return json({ error: "Please request a new code" }, 400);
      payload.otp = String(body.otp ?? "");
      payload.verification_id = String(body.verification_id);
    }

    const res = await fetch(`${OTP_BASE}/${action}`, {
      method: "POST",
      headers: { Authorization: `Bearer ${otpKey}`, "Content-Type": "application/json" },
      body: JSON.stringify(payload),
    });
    const out = await res.json().catch(() => null);
    if (!res.ok || !out?.success) {
      console.error("OTP service", action, res.status, JSON.stringify(out?.error));
      const msg: Record<number, string> = {
        400: "Wrong or expired code",
        401: "Login server key is not valid",
        429: "Too many tries. Wait a moment and try again",
        502: "Could not deliver the email",
      };
      return json({ error: msg[res.status] ?? "Code service is not responding" }, res.ok ? 502 : res.status);
    }

    if (action !== "verify") {
      const id = out.data?.verification_id ?? (await ticketOk() ? body.verification_id : null);
      if (!id) return json({ error: "Code service sent no verification id" }, 502);
      return json({ verification_id: id, ticket: await sign(service, `${id}|${email}`) });
    }

    // Code is correct: give the app a real Supabase session for this email.
    const admin = createClient(url, service, { auth: { persistSession: false } });
    const link = await admin.auth.admin.generateLink({ type: "magiclink", email });
    if (link.error) throw link.error;
    const login = createClient(url, service, { auth: { persistSession: false } });
    const { data, error } = await login.auth.verifyOtp({
      token_hash: link.data.properties.hashed_token,
      type: link.data.properties.verification_type,
    });
    if (error || !data.session) throw error ?? new Error("No session");

    await moveGuest(admin, body.guest_token, data.session.user.id);
    return json({ refresh_token: data.session.refresh_token });
  } catch (err) {
    console.error("otp-auth error", err instanceof Error ? err.message : err);
    return json({ error: "Something went wrong. Please try again." }, 500);
  }
});
