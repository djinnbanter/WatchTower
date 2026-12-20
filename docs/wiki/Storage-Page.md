# Storage page

The **Storage** page, in the **Ops** group next to **Backups**, shows how much disk the server has left and where the space goes. It is for anyone who runs the server on a drive that can fill up.

WatchTower measures these folders. It never deletes or moves files to make space.

## When to open it

- An issue says the disk is filling.
- You want to know how many weeks of space are left.
- You want to find out which folder is growing.

## What you see

The line under the page name says how much is free and, when the recent trend allows it, how long that lasts. For example: "149.9 GB free of 176.6 GB. At this rate it lasts about 14 weeks." If there is not enough history yet, the line gives the free space alone and says so.

| Part | What it tells you |
|------|-------------------|
| **Disk bar** | The whole drive split into backups, the world, the rest of the server, other files on the disk and free space. |
| **Free space, last 14 days** | One column a day. The last one is today. |
| **Where the space goes** | The folders on the server drive, as a list or as a map. |

## Folders and the space map

**Folders** is the default view. Each row shows a folder, its size, its share of the folder above and its file count. Open a row to see what is inside it. The magnifier shows only that folder.

**Space map** draws the same folders as boxes. A bigger box is a bigger folder.

- Colour tells you the kind: world, mods, logs, backups, WatchTower or other. Within a kind, a darker box is a bigger one.
- Hover over a box, or move to it with the keyboard, to see its name, size, share and file count.
- A box under about 1.5% of the view joins one **N smaller folders** box. Open it like a folder to see them one by one.
- Click a box to select it. Double click it, press Enter, or use **Go into** in the details panel to open it. **Back**, the path above the map and the Escape key take you back out.
- Arrow keys move between boxes.

**Include backups** adds the backup folders to the picture. Turn it off to see the server folder alone.

## What to do next

1. If the runway is short, read the disk bar and open the biggest folder.
2. If backups take most of the drive, see [[Backups]].
3. If the drive is shared with other things, the **Other files on the disk** part of the bar is where they show up.

## Related

- [[Backups]]
- [[Insights]]
- [[Issues]]
