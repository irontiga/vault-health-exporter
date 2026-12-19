# Set up a Vault Health receiver

This is a file webhook. The phone checks a path with GET, uploads missing bytes with PUT, then checks the stored checksum with GET. A generic POST webhook will not work. The [included Worker](worker.mjs) is a private file inbox. It does not parse health records, publish downloads or update a database.

## Hand this task to an agent

> Set up the receiver in `receiver/` for one user and one vault. Confirm the intended Cloudflare account, data location, bucket retention and costs before provisioning. Use a new private bucket and a unique Worker name. Keep the token in a secret manager and Wrangler secrets. Never paste it in chat, source, URLs or logs. Test with synthetic data and remove the test object. Report the HTTPS base URL, bucket, secret reference, test results, retention and rollback steps. Stop before enabling real uploads on a phone. Do not request any health files.

The operator needs Node.js 22.12+ with npm, Cloudflare Workers and R2 enabled, and permission to manage this Worker, its secrets and bucket. Check [R2 pricing](https://developers.cloudflare.com/r2/pricing/) and storage policies first. The receiver sees plaintext health data over TLS, including any GPS points and export change tokens. Use a host and account you trust. Pick a self-hosted endpoint instead if the data must stay on your own hardware.

## 1. Prepare and test locally

Run commands from `receiver/`. Review [wrangler.toml](wrangler.toml) and change both `name` and `bucket_name` to unused names for your account. Keep the `VAULT` binding. Use a dedicated R2 bucket with no public domain, r2.dev access or public listing. The default configuration disables Worker observability and preview URLs. Do not add request body or header logging.

Use a fresh, throwaway local secret. In PowerShell:

```powershell
$env:VAULT_TOKEN = node -p "require('node:crypto').randomBytes(32).toString('hex')"
"VAULT_TOKEN=$env:VAULT_TOKEN" | Set-Content -Encoding ascii .dev.vars
npx --yes wrangler@4 dev --local
```

In another PowerShell terminal in the same directory:

```powershell
$env:VAULT_TOKEN = (Get-Content .dev.vars -Raw).Trim().Split('=',2)[1]
node smoke.mjs http://127.0.0.1:8787
Remove-Item Env:VAULT_TOKEN
```

On macOS or Linux:

```sh
umask 077
export VAULT_TOKEN=$(openssl rand -hex 32)
printf 'VAULT_TOKEN=%s\n' "$VAULT_TOKEN" > .dev.vars
npx --yes wrangler@4 dev --local
# In a second shell in receiver/:
export VAULT_TOKEN=$(cut -d= -f2 .dev.vars)
node smoke.mjs http://127.0.0.1:8787
unset VAULT_TOKEN
```

Stop Wrangler with Ctrl+C. Remove the temporary `.dev.vars` and clear the first shell's environment variable. Local R2 objects are under `.wrangler/`. Both paths are git-ignored. Do not point a phone at this HTTP test endpoint.

## 2. Deploy to Cloudflare

Use Wrangler from the same directory. Sign in interactively or use a suitably scoped Cloudflare API token from your secret manager. Confirm the account with `whoami`. Replace the bucket argument below with the exact name configured above. Inspect existing resources first to avoid changing another service.

```sh
npx --yes wrangler@4 login
npx --yes wrangler@4 whoami
npx --yes wrangler@4 r2 bucket list
npx --yes wrangler@4 r2 bucket create vault-health-private
npx --yes wrangler@4 deploy
npx --yes wrangler@4 secret put VAULT_TOKEN
```

The first deployment returns 503 until configured. Generate **32 random bytes as 64 hex characters** in a password manager for production. Supply that value at the hidden secret prompt, independent of the Cloudflare API token and the local secret. [Wrangler secrets](https://developers.cloudflare.com/workers/configuration/secrets/) deploy a new Worker version. Keep the resulting HTTPS origin, for example `https://vault-health-receiver.example.workers.dev`. Exclude `/api/v1/file`, query strings and credentials.

## 3. Prove delivery before connecting a phone

Inject the production secret into the test process as `VAULT_TOKEN` using your secret manager. Verify the origin before sending it. The script refuses redirects. Run only against this dedicated receiver, as the test intentionally sends malformed requests and stores one tiny synthetic object.

```sh
node smoke.mjs https://vault-health-receiver.example.workers.dev
```

Expect unauthorized 401, invalid paths and hashes 400, rejected POST 405, valid missing files 404, corrupt PUT rejected, still missing 404, creation 201, match 200, idempotent repeat 200, conflicts 409 and a final match 200. The test also checks snapshot and route filenames and denies unauthorized access to a stored object. A successful run prints the synthetic object key. Check it in the Cloudflare R2 dashboard, then delete **only that key** before connecting any importer. Clear the environment variable. Never use real health exports for diagnostics.

On Android, choose a folder, grant the desired access and make a small snapshot. Under **Settings → Server sync**, enter the base URL and secret, then tap **Save & sync now**. All existing eligible files in that folder are checked, even older exports with GPS or previously selected record types. Check **Activity → Transfers** for Uploaded. **Recheck all files** should produce Matched without moving the last upload time. Check the R2 object key and size. A receipt confirms file storage only. Downstream parsing is separate.

## Wire contract for any HTTPS server

| Request | Required response |
| --- | --- |
| Both methods | Validate `X-Vault-Token` before revealing whether a file exists. Require `X-Sha256`, the lowercase 64-hex SHA-256 of every byte including the manifest and final newline. Send `Cache-Control: private, no-store` and bypass proxy caches. |
| GET `/api/v1/file/{directory}/{name}` | 404 only if absent, 200 with `{"match":true}` for the same hash, 409 or 200 with `{"match":false}` for a conflict. Never return file bytes. Keep JSON below 8 KiB. |
| PUT same path | Fixed-length `application/octet-stream` with raw NDJSON bytes. Stream, verify the digest and commit atomically before returning 2xx. On a repeat, acknowledge the same hash. Never replace different bytes. |
| Follow-up GET | Immediately return 200 with `{"match":true}`. A login page or a 2xx PUT alone is insufficient. |

Accept only the [filename allowlist](worker.mjs). Examples include `snapshots/health-connect-2026-01-01_to_2026-01-30.ndjson`, `deltas/health-connect-delta-2026-01-31T091500Z.ndjson` and `deltas/health-connect-route-2026-01-31T091500Z-2.ndjson`. Reject unexpected directories, separators, extensions and traversal. The phone skips files missing nonempty `.sha256` sidecars. Before sending bytes it checks the actual file against the sidecar. For legacy snapshots, the local sidecar may be SHA-256 of the raw SHA-256 digest. The HTTP header is always standard single-pass SHA-256. Sidecars and Markdown never go over the wire. The manifest's own payload digest excludes the manifest and differs from the transport digest.

For self-hosting, terminate TLS with a certificate Android trusts, forward both custom headers and methods, stream to a private temporary file on the destination volume and verify SHA-256 before an atomic create-if-absent operation. On collision compare the existing digest. Enforce body and time limits, rate-limit requests, disable caching and protect logs. If building an importer, validate schema/version and manifest, deduplicate by path and digest, process snapshots before chronological deltas, apply upserts by record ID and honor delete tombstones. Do not treat a route patch as a full snapshot.

The Worker delegates checksum verification and conditional creation to [R2 put](https://developers.cloudflare.com/r2/api/workers/workers-api-reference/#r2putoptions). Use only this Worker to write to the bucket. GET trusts the metadata recorded during that verified write.

## Operations and failure recovery

- **401/403 or redirects** — verify the base origin and token. Browser challenges, SSO pages and redirects cannot authenticate the app. Do not turn off TLS. Keep the custom token check enabled.
- **413** — the example caps uploads at 100,000,000 bytes. Check [Cloudflare request limits](https://developers.cloudflare.com/workers/platform/limits/#request-limits). Use smaller date ranges or a self-hosted receiver for larger snapshots. A rejected large file remains local and will retry.
- **409** — preserve both versions. Compare checksums privately and investigate the naming conflict. Do not overwrite the remote copy automatically.
- **422 or 503** — check local file integrity, R2 binding, Worker secret and service availability. Some storage failures can surface as 503. Recheck after fixing the cause. A retry sends the complete file.
- **Missing remote files** — automatic scans skip previously confirmed path/hash pairs. Use **Recheck all files** after restoring or emptying a bucket. Changing URL or token clears local receiver history.
- **Rotation and rollback** — turn off sync on the phone, replace `VAULT_TOKEN` with `wrangler secret put` and update the phone. For shutdown, disable sync, revoke the secret and remove the Worker route or deployment. R2 objects persist until explicitly deleted or expired. Define a retention policy, including backups, and review access periodically. Health Connect deletions do not erase historical exports.
