// Lamboorg to-do sync on Cloudflare Workers (free tier is plenty).
// Stores the already-encrypted sync file in Workers KV; the Worker never sees your to-dos.
//
// Setup (see README.md in this folder):
//   npx wrangler kv namespace create LAMBOORG      -> put the id into wrangler.toml
//   npx wrangler secret put TOKEN                  -> any long random string
//   npx wrangler deploy
// In the app: Settings -> To-do sync -> Server, URL https://<worker>.workers.dev/tasks, token = TOKEN.

const MAX_BYTES = 5 * 1024 * 1024;

function equalTime(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

export default {
  async fetch(request, env) {
    const auth = request.headers.get("Authorization") || "";
    if (!env.TOKEN || !equalTime(auth, `Bearer ${env.TOKEN}`)) {
      return new Response("unauthorized", { status: 401 });
    }
    const name = new URL(request.url).pathname.replace(/^\/+/, "") || "tasks";
    if (!/^[A-Za-z0-9._-]{1,64}$/.test(name)) return new Response("bad name", { status: 400 });

    const current = await env.LAMBOORG.getWithMetadata(name, { type: "arrayBuffer" });
    const etag = current.value === null ? null : `"${(current.metadata && current.metadata.v) || "0"}"`;

    if (request.method === "GET") {
      if (current.value === null) return new Response("not found", { status: 404 });
      return new Response(current.value, {
        headers: { "Content-Type": "application/octet-stream", ETag: etag, "Cache-Control": "no-store" },
      });
    }

    if (request.method === "PUT") {
      const ifMatch = request.headers.get("If-Match");
      const ifNoneMatch = request.headers.get("If-None-Match");
      if (ifNoneMatch === "*" && etag !== null) return new Response("exists", { status: 412 });
      if (ifMatch && ifMatch !== etag) return new Response("changed", { status: 412 });
      const body = await request.arrayBuffer();
      if (body.byteLength === 0 || body.byteLength > MAX_BYTES) return new Response("bad size", { status: 413 });
      const v = crypto.randomUUID();
      await env.LAMBOORG.put(name, body, { metadata: { v } });
      return new Response(null, { status: 204, headers: { ETag: `"${v}"` } });
    }

    return new Response("method not allowed", { status: 405 });
  },
};
