# Accounts and audit log

WatchTower has named logins for people who share a dashboard, and a short record of who changed what. There are three roles. This is not a full permission matrix.

---

## Roles

| Role | What it can do |
|------|----------------|
| **Owner** | Everything, including adding, changing and removing accounts. |
| **Admin** | Operate the dashboard: settings, acknowledgements, suppressions, scans. Cannot manage accounts. Starts with no extra powers (see below). |
| **Viewer** | Read only. Any write is refused with `read_only_account`. Viewers cannot make a support pack. |

An admin starts with none of these powers. The owner ticks the ones to allow, per admin, in **Settings → Accounts**:

| Checkbox | Lets the admin |
|----------|----------------|
| **Allow mod jar changes** | Download or replace mod jars (only when mod downloads are on) |
| **Allow disable / enable** | Disable and enable mods |
| **Allow mod config edits** | Edit mod config files |
| **Allow crash review** | Acknowledge crashes and issues |
| **Allow support compose** | Make a support pack |

The owner has all of them. Only the owner runs the full setup wizard. Other accounts sign in, change their temporary password, and go straight to the dashboard.

The bottom of the side rail shows who is signed in. Use **Sign out** when you are done, especially on a shared PC.

---

## Add someone

1. Sign in as the owner.
2. Open **Settings → Accounts** and select **Add User**.
3. In **Create New Dashboard Account**, pick a username and a role, then select **Create Account**.
4. WatchTower shows **Temporary password for** that user once. Copy it and hand it over outside WatchTower, for example in a password manager share. Do not post it in a public chat. Select **Dismiss** when done.
5. The new user signs in, changes the password, and can turn on 2FA under **Settings → Security & 2FA**.

Changing someone's role, or disabling them, ends their sessions straight away. They must sign in again.

---

## Reset, disable or remove an account

Each account in **Settings → Accounts** has three buttons. Each one asks you to confirm first, with **Confirm** and **Cancel**. Your own row has no buttons.

| Button | Effect |
|--------|--------|
| **Reset password** | Gives that user a new temporary password, shown once. They must change it at the next sign-in. |
| **Disable** / **Enable** | Stops or allows sign-in without removing the account. A disabled account shows a **Disabled** badge. |
| **Delete** | Removes the account. The question reads "Remove <user>?" |

Your own row shows a **You** badge. An account with 2FA on shows **2FA Enforced**.

---

## Link a Minecraft player

You can link your account to a Minecraft player. The side rail then shows that player's skin. This is optional and does not change how you sign in.

Open **Settings → General** and use the **Minecraft player** link there. Pick a player or clear the link.

Heads come through your server, which fetches each one and keeps it for 24 hours. Only players the server has seen get a head. Heads are off until the owner turns them on in **Settings → Internet use**. When they are off, or an image fails, the rail shows a letter instead.

---

## Get the owner back in

| Situation | What to do |
|-----------|------------|
| You forgot the owner password | Someone with OP level 4 runs `/watchtower dashboard reset-password`. A new random password goes to `watchtower/first-password.txt`. You must change it at the next sign-in. |
| You lost the authenticator app | Sign in with your password, then use a recovery code in place of the authenticator code. Or run `/watchtower dashboard reset-password clear-2fa`. |
| Nothing else works | Stop the server, delete `watchtower/dashboard-auth.json` and start again. The `watchtower` account comes back with a new random password in `watchtower/first-password.txt`. |

A recovery code replaces the authenticator code only. You still type the password first.

If you wipe the auth file, other accounts are gone and need adding again. See [[Security-and-Access]] for the full lockout table.

---

## Audit log

Open **Settings → Audit Log**. The owner and admins can see it. Viewers cannot. Entries are newest first, and you can filter by all, changes, accounts, sign-ins and blocked, or search by actor or event.

It records:

- Settings saves
- Issue and crash acknowledgements and suppressions
- Account created, role changed, disabled, deleted and password reset
- Sign-ins and failures, sign-outs, 2FA turned on or off, password changes
- Blocked writes, such as a viewer trying to change something

WatchTower keeps the newest 2000 entries and drops anything older than 90 days. Old rows are pruned when a new one is added.

The log is the file `watchtower/audit-log.jsonl`, one entry per line. It holds user names and client IP addresses, so it never goes into a support pack.

---

## Files

| Path | Purpose |
|------|---------|
| `watchtower/dashboard-auth.json` | Accounts: hashed passwords, roles, optional 2FA. Do not edit it by hand. |
| `watchtower/audit-log.jsonl` | The audit log. |
| `watchtower/.auth-key` | Encrypts the 2FA secrets. Keep it with the auth file. |

Use **Settings → Security & 2FA** for your own password and 2FA. Use **Settings → Accounts** for other people.

---

## When you upgrade from an old WatchTower

Your existing user name and password keep working, and that account becomes the owner. Everyone signs in again after the restart. Before it first rewrites the credential file in the new layout, WatchTower copies the old file once to a `.bak` file next to it and never overwrites that copy.

If you roll back to an old WatchTower build and change the password there, the old build rewrites the file without the account list. Extra accounts are lost. After you upgrade again only the owner comes back, so add the others again.

---

## See also

- [[Security-and-Access]] for first sign-in, 2FA and the SSH tunnel
- [[Build-a-Support-Pack]]
- [[Configuration]]
- [[On-disk-Files]]
- [[HTTP-API]] for `/api/accounts`, `/api/audit-log` and the role refusal codes
