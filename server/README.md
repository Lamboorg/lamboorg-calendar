# To-do sync servers

Both store one already-encrypted file per name (default `tasks`). They can't read your to-dos:
the app encrypts with your sync passphrase before anything leaves the phone.

## Cloudflare Worker

```fish
cd server
npx wrangler login
npx wrangler kv namespace create LAMBOORG   # copy the id into wrangler.toml
npx wrangler secret put TOKEN               # paste a long random string
npx wrangler deploy
```

App: **Settings → To-do sync → Server**, URL `https://lamboorg-sync.<your-subdomain>.workers.dev/tasks`, token = the secret.

## Your own machine

```fish
set -x LAMBOORG_TOKEN (openssl rand -hex 24)
echo $LAMBOORG_TOKEN    # paste this into the app
python3 server/lamboorg_sync_server.py --port 8787
```

App URL: `http://<machine-ip>:8787/tasks`. Plain http is accepted only for home-network and
Tailscale addresses; use https (Caddy, Tailscale serve…) for anything else.

## WebDAV

No server code needed: Nextcloud, ownCloud or any WebDAV share works. Use the full file URL,
e.g. `https://cloud.example.com/remote.php/dav/files/USER/lamboorg-tasks.lmb`.
