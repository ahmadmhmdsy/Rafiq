# Security

## Report a problem

Please don't open a public issue for a security problem. Use **Security → Report a vulnerability** on the
GitHub repository. Say which version you use, what happens and how to repeat it. Leave out keys, tokens,
pairing links and your server address.

RafiqSham is maintained by one person, so there is no promised response time. Only the newest version gets fixes.

## What RafiqSham protects

- The server listens on `127.0.0.1` by default. The phone reaches it over HTTPS through Tailscale Serve.
- Pairing codes work once and expire after 10 minutes. Repeated wrong codes are blocked for a while.
- Each phone has its own token. The server stores only a hash of it, and you can revoke it.
- Approval is for one action. RafiqSham never grants "always allow", and an unanswered request is denied.
- Push messages carry only ids and are encrypted for your phone.
- On a locked phone, approval details are hidden and approving needs an unlock by default.
- The app keeps its keys in the Android Keystore and leaves its data out of Android backups.

## What RafiqSham does not protect against

- **The coding agent itself.** It runs as your Windows user. A worktree is not a sandbox, and an agent can act
  without asking if its own settings allow it.
- **Instructions hidden in files or web pages** that an agent reads. Read each request before you approve it.
- **Someone who controls your PC**, your Windows account or an unlocked, paired phone.
- **A server exposed to the internet.** Don't use Tailscale Funnel, port forwarding or `--allow-lan` on a
  network you don't trust.

## Keep private

Never commit or share `~/.rafiq/.env`, `vapid_private.pem`, `rafiq.db`, `server.log`, a backup of that folder,
or a pairing link that hasn't expired.
