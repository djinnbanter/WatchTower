# Quick Start Checklist

This tutorial takes you from the first sign-in to a dashboard that is watching your server. It is for someone who has just finished [[Installation]] and started the server once. Allow 10 to 15 minutes.

When you finish you will have your own login, a completed setup, a fresh **Sources** page and a known place for backups.

---

## Before you start

- The jars are in `mods/` and the server has started once.
- The server folder has a `watchtower/` folder.
- You can reach the dashboard. A new install listens on the server only, so use the SSH tunnel from [[Installation]] and open `http://127.0.0.1:8787`. Under a hosting panel, see [[Hosting-Panels]].

---

## 1. Sign in

1. Open the dashboard in your browser. The sign-in page has **Username** and **Password** fields and a **Remember me** box.
2. Sign in as `watchtower`. The password is in `watchtower/first-password.txt` on the server. Open that file and copy the password.
3. WatchTower stops you at **Set up your account**. Enter a new username (3 to 32 letters, numbers, `_` or `-`, and not `watchtower`), your current password, a new password of at least 8 characters, and the new password again.
4. Select **Save and continue**.

The first password stops working once you change it. If you lose the new one, see [[Security-and-Access]].

---

## 2. Finish the setup wizard

The wizard opens full screen after you save your account. It has two parts. Select **Next** to move on.

**Part one sets up the server.**

1. **This server** introduces WatchTower and shows the server name and loader it found.
2. **Your desk** sets the theme, accent and timezone.
3. **Scan settings** asks how far back the first scan looks: **Recent** (1 day), **This week** (7 days), **This month** (30 days) or **Custom**. A longer window makes the first scan slower on a big pack. The same step has the storage choice, **JSON files (default)** or **Database**. Leave it on the default unless you have read [[Storage-Engine]].
4. **Internet use** lists every call WatchTower can make to another site. Every one is off until you turn it on. See [[Internet-Use]].
5. **Initial check** has a **Run initial check** button. It reads the server once to build a starting picture. **Next** stays locked until it finishes.
6. **Data backups** asks where your backups live: **Folder on this server**, **Panel or cloud**, or **Not tracking**. WatchTower never guesses the path. You can skip this step and come back.
7. **Secure your account** offers **Turn on two-factor authentication**. You can skip it and turn it on later.

**Part two is a short tour, and you can skip all of it.** **Check the desk** and **What to fix next** show where to look first, then **Additional info** and **Open the desk** finish the wizard. On the last screen, select **Open the desk**.

If you skipped backups or two-factor login, **Overview** shows a reminder chip for each until you finish the step or dismiss the chip.

To run the wizard again, open **Settings → About** and select **Relaunch setup wizard**. The owner can also add `?setup=1` to the dashboard address.

---

## 3. Check that WatchTower is watching

1. Open **Sources** in the **Ops** group.
2. Find **Pipeline Freshness**. The **Watching** and **Scanning** layers should show recent times.

Right after the first start a layer can say it is waiting for its first pass. Check again in a minute. If a layer stays stale, see [[Troubleshooting]].

[[Sources]] explains each row, and [[Understanding-Data-Sources]] explains the two layers.

---

## 4. Set up backup checks

Open **Backups**. If you chose a folder or a panel in the wizard, you see your archives here. If you chose **Not tracking**, the page says so, and that is a valid choice.

To point WatchTower at a backup folder or a panel, follow [[Set-Up-Backup-Checks]].

---

## 5. Turn on two-factor login

Do this if anyone outside your home network can reach the dashboard. If you skipped it in the wizard, open **Settings → Security & 2FA**, choose **Set up two-factor authentication**, scan the code with an authenticator app and enter the code under **Verify & Enable**. Save the recovery codes it shows.

A recovery code replaces the 2FA code at sign-in. It does not replace your password. [[Security-and-Access]] has the full steps.

---

## 6. Review a public host

If the server is on the internet, do not open port 8787. Keep `dashboardBindHost` at `127.0.0.1` and use an SSH tunnel, as in [[Installation]]. [[Security-and-Access]] covers the rest.

---

## Where to go next

| You want to | Go to |
|-------------|-------|
| Learn what each page does | [[Dashboard-Tabs]] |
| Read the health picture | [[Dashboard-Overview]] |
| Watch the server right now | [[Live-Charts]] |
| Share a snapshot with a host or mod author | [[Build-a-Support-Pack]] |
| Fix a problem | [[Troubleshooting]] |
