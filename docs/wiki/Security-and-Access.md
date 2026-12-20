# Security and Access

This page covers how to sign in to the WatchTower dashboard, turn on two-factor sign-in, get back in when you are locked out, and reach the dashboard safely from home. The dashboard asks for a username and password. Treat it like any admin panel. Keep port 8787 on localhost or behind an SSH tunnel, and never open it to the internet.

---

## First sign-in

1. Open `http://<your-server-ip>:8787`.
2. Sign in as `watchtower`. The password is in `watchtower/first-password.txt`.
3. Choose a new password. It must be at least 8 characters. WatchTower makes you change it before you do anything else.
4. Optional: turn on two-factor sign-in (next section).

The file `first-password.txt` is removed once you change the password.

---

## Turn on two-factor sign-in

1. Open **Settings → Security & 2FA**.
2. Select **Set up two-factor authentication**.
3. Scan the QR code with an authenticator app such as Google Authenticator or Authy.
4. Type the 6-digit code into **Confirm 6-digit authenticator code**.
5. Save the recovery codes when WatchTower shows them. They appear once.

After that, sign-in asks for your password, then for a code. On the **Two-factor authentication** screen, type the **Authenticator code**, or select **Use a recovery code** and type one of the codes you saved.

A recovery code replaces the authenticator code only. You still type the password first. A recovery code does not get you in without the password.

To turn 2FA off, go back to **Settings → Security & 2FA** and select **Disable 2FA (requires password + code)**.

---

## Locked out

| Situation | What to do |
|-----------|------------|
| You never changed the first password | Read it in `watchtower/first-password.txt`. |
| You forgot the password | Someone with OP level 4 runs `/watchtower dashboard reset-password` in the server console or in game. Only the owner account can be reset this way. |
| You lost the authenticator app | Sign in with your password, then use a recovery code. Or run `/watchtower dashboard reset-password clear-2fa`, which also removes 2FA and the recovery codes. |
| Nothing else works | Stop the server, delete `watchtower/dashboard-auth.json`, and start the server. The `watchtower` account comes back. Other accounts are gone and need adding again. |

`reset-password` keeps the owner's username. It writes a new random password to `watchtower/first-password.txt` and signs everyone out. You must change that password at the next sign-in. The server log names the file. It never prints the password.

---

## Reach the dashboard from home (SSH tunnel)

Use this when the dashboard only listens on localhost. On your own PC run:

```bash
ssh -L 8787:127.0.0.1:8787 user@your-server
```

Then open `http://127.0.0.1:8787` in a browser on your PC.

A new install listens on localhost only. If your `config/watchtower-server.toml` was made by an older install, check that it says:

```toml
dashboardBindHost = "127.0.0.1"
```

To reach the dashboard directly, for example through a hosting panel's port mapping, set `dashboardBindHost = "0.0.0.0"` and restart the server. Keep the port behind a tunnel or firewall.

If the dashboard listens on `0.0.0.0`, WatchTower shows a yellow banner. Sign-in is still required, but anyone who can reach the port can try to sign in. On bloom.host, Pterodactyl and public VPS hosts, do not forward port 8787 to the world.

---

## Reach it by a DNS name (`DASHBOARD_ALLOWED_HOSTS`)

The dashboard refuses a request addressed to a host name it does not know. This stops another web page from reaching it under its own name. It already knows `localhost`, `127.0.0.1`, `[::1]`, the bind address, the machine name and the IP address of every network card. The tunnel and LAN steps above need nothing extra.

If you open the dashboard through a DNS name, or through a proxy that keeps the original `Host` name, the request gets a `421` answer: "Unknown host name. Add it to DASHBOARD_ALLOWED_HOSTS in watchtower.conf." Add the name to `watchtower/watchtower.conf` as a comma-separated list, with no `http://` and no port, then restart Minecraft:

```
DASHBOARD_ALLOWED_HOSTS=panel.example.com,status.example.com
```

---

## Limits and what is stored

- Five wrong passwords in 15 minutes lock that IP address and that account name out for a while. Wait 15 minutes.
- A wrong authenticator code is also limited per sign-in and per account over 15 minutes.
- A sign-in lasts 24 hours. With **Remember me** it lasts 7 days.
- Passwords are stored hashed in `watchtower/dashboard-auth.json`.
- Scripts and styles are served from the server itself.
- A `dashboardAuthToken` line left in an old config file is ignored.

---

## See also

- [[Accounts-And-Audit-Log]] for roles and the audit log
- [[Dashboard-Overview]]
- [[Commands]]
- [[Configuration]]
- [[Troubleshooting]]
