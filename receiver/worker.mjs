// This endpoint stores opaque exports. It never returns their contents.
const route = /^\/api\/v1\/file\/(snapshots\/health-connect-\d{4}-\d{2}-\d{2}_to_\d{4}-\d{2}-\d{2}(?:-\d+)?\.ndjson|deltas\/health-connect-(?:delta|route)-\d{4}-\d{2}-\d{2}T\d{6}Z(?:-\d+)?\.ndjson)$/
const encode = new TextEncoder()

function reply(status, data) {
  return Response.json(data, { status, headers: { "Cache-Control": "private, no-store" } })
}

async function authorized(token, expected) {
  if (!token || token.length > 1024) return false
  const digest = value => crypto.subtle.digest("SHA-256", encode.encode(value))
  const [a, b] = await Promise.all([digest(token), digest(expected)])
  return crypto.subtle.timingSafeEqual(a, b)
}

async function check(bucket, key, sha) {
  const found = await bucket.head(key)
  if (!found) return reply(404, { error: "absent" })
  if (found.customMetadata?.sha256 !== sha) return reply(409, { error: "name conflict" })
  return reply(200, { match: true })
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url)
    if (url.protocol !== "https:" && !["localhost", "127.0.0.1"].includes(url.hostname)) {
      return reply(400, { error: "HTTPS required" })
    }
    if (!env.VAULT || !env.VAULT_TOKEN || env.VAULT_TOKEN.length < 32) {
      return reply(503, { error: "receiver not configured" })
    }
    if (!(await authorized(request.headers.get("X-Vault-Token"), env.VAULT_TOKEN))) {
      return reply(401, { error: "unauthorized" })
    }
    const key = route.exec(url.pathname)?.[1]
    if (!key || url.search) return reply(400, { error: "invalid path" })
    if (!["GET", "PUT"].includes(request.method)) return reply(405, { error: "use GET or PUT" })
    const sha = request.headers.get("X-Sha256")
    if (!/^[a-f0-9]{64}$/.test(sha ?? "")) return reply(400, { error: "invalid digest" })
    try {
      if (request.method === "GET") return await check(env.VAULT, key, sha)
      const length = Number(request.headers.get("Content-Length"))
      if (!request.body || !Number.isSafeInteger(length) || length < 1) {
        return reply(400, { error: "positive Content-Length required" })
      }
      if (length > 100_000_000) return reply(413, { error: "file exceeds 100 MB" })
      // Let R2 verify the stream before committing. If two writers race, only one creates it.
      const saved = await env.VAULT.put(key, request.body, {
        sha256: sha,
        customMetadata: { sha256: sha },
        onlyIf: new Headers({ "If-None-Match": "*" }),
      })
      if (!saved) return await check(env.VAULT, key, sha)
      return reply(201, { match: true })
    } catch (err) {
      if (/checksum|digest|hash mismatch/i.test(String(err))) return reply(422, { error: "checksum rejected" })
      return reply(503, { error: "storage unavailable" })
    }
  },
}
