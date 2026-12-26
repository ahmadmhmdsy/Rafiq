# Privacy

Applies to version 0.9. RafiqSham has no accounts, ads, analytics or crash reporting, and its developer runs no
server that receives your data.

## What stays with you

- **On your PC**, in `~/.rafiq`: tasks, agent output, approvals, chat, costs, paired phones, logs and keys. Task
  changes are in git worktrees. They stay until you delete them.
- **On your phone**: a copy of recent tasks, approvals and chat, plus settings, logs and encrypted keys.
  Uninstalling the app removes it.

## What is sent to others, and when

| Who | When | What |
|---|---|---|
| Your coding agent's provider | You run a task | Whatever the agent sends, which can include your code. The agent's own terms apply |
| Your chat model's provider | You use chat | Your messages, recent chat, your memory files and information about your tasks |
| A provider you add in the app | You use the app's own assistant | Your messages and the results of the tools it uses. The request goes straight from the phone |
| Google | Instant alerts are delivered by Google (the default on phones with Google services) | An encrypted message, its time and size, and a push address for this installation. Google can't read the content |
| ntfy, or another push app | You choose it instead of Google | The same encrypted message, time, size and push address |
| Telegram | You set up your own bot | Task titles and states, and a short description of the action that needs approval. **Telegram can read these** |
| Tailscale | You use it to connect | Connection information, under Tailscale's own terms |

The encrypted push message contains only a number, the kind of alert and ids. The phone then gets the details
directly from your server.

## Permissions in the app

- **Internet and network state:** to reach your server and any provider you add.
- **Camera:** to scan the pairing code. Pictures aren't saved. You can paste the link instead.
- **Notifications:** to show alerts.

## Turn things off or delete data

- Turn off alerts, or change who delivers them: **Settings → Notifications**.
- Remove a phone: forget the server in the app, and run `rafiqsham devices revoke` on the PC.
- Delete server data: stop the server, then delete `~/.rafiq`. This can't be undone.
