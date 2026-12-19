// Node 22+. Only synthetic bytes. One tiny object is retained per run.
import { createHash, randomInt } from "node:crypto"
import assert from "node:assert/strict"

const base = new URL(process.argv[2] || "http://127.0.0.1:8787")
assert(base.protocol === "https:" || ["localhost", "127.0.0.1"].includes(base.hostname))
assert(!base.username && !base.password && !base.search && !base.hash)
const secret = process.env.VAULT_TOKEN
assert(secret?.length >= 32, "Set VAULT_TOKEN in the environment")
const path = "/api/v1/file/deltas/health-connect-delta-2000-01-01T000000Z-" + randomInt(1e9) + ".ndjson"
const payload = '{"synthetic":true}\n'
const hash = data => createHash("sha256").update(data).digest("hex")
const sha = hash(payload)
async function probe(method, status, { token = secret, digest = sha, body, url = path } = {}) {
  const result = await fetch(base.href.replace(/\/$/, "") + url, {
    method, body, redirect: "error",
    headers: { "X-Vault-Token": token, "X-Sha256": digest, "Content-Type": "application/octet-stream" },
  })
  assert.equal(result.status, status, method + " expected " + status + " got " + result.status)
  const text = await result.text()
  if (status === 200) assert.equal(JSON.parse(text).match, true)
  assert(!text.includes("synthetic") && !text.includes(secret))
  console.log(method, status, "OK")
}
await probe("GET", 401, { token: "invalid" })
await probe("GET", 400, { url: "/api/v1/file/deltas/invalid.ndjson" })
await probe("GET", 400, { digest: "bad" })
await probe("POST", 405)
await probe("GET", 404, { url: path.replace("delta-", "route-") })
await probe("GET", 404, { url: path.replace(/deltas\/.+Z-/, "snapshots/health-connect-2000-01-01_to_2000-01-02-") })
await probe("GET", 400, { url: path + ".sha256" })
await probe("GET", 404)
await probe("PUT", 422, { body: "wrong" })
await probe("GET", 404)
await probe("PUT", 201, { body: payload })
await probe("GET", 401, { token: "invalid" })
await probe("GET", 200)
await probe("PUT", 200, { body: payload })
await probe("PUT", 409, { body: "different", digest: hash("different") })
await probe("GET", 409, { digest: hash("different") })
await probe("GET", 200)
console.log("Passed. Remove the synthetic R2 object:", path.slice("/api/v1/file/".length))
