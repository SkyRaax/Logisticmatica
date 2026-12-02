# Logisticmatica

A Fabric mod for Minecraft **26.3** that turns Litematica's material handling into a
collaborative, server-aware build-logistics system.

Logisticmatica is an add-on for [Litematica](https://modrinth.com/mod/litematica). It keeps
Litematica's schematic engine and adds the parts that get painful on large multiplayer builds: a
configurable material HUD, container tracking, persistent block swaps and, with the optional
server component, shared projects with live sync, roles, delivery assignments and an activity log.

> **Version 0.2.2.** See [CHANGELOG.md](CHANGELOG.md) for everything that changed.

## Features

**Material list and HUD**

- The full material list, searchable, sortable and filterable, as one live view shared by the menu
  and the HUD. The HUD can be positioned, scaled, kept visible with the chat open and split into pages.
  By default it shows what is still left to place (`have / left`), hides finished materials and
  shows 12 rows per page.
- Amounts as plain numbers, stacks or shulker boxes (`2 SB + 5 st + 12`).
- Hover a material to see how much is in your inventory and in which tracked containers it is,
  nearest first. Left-click highlights those containers in the world, right-click sets a waypoint
  that the HUD follows with an arrow and the distance.
- Build and collection progress in percent in the HUD and in the project list.
- Copy the missing materials to the clipboard or export the whole list as CSV.

**Containers**

- Mark containers so their contents count towards the list. Marking a container that belongs to
  another schematic moves it over.
- **Mark Area** marks every container in the current Litematica selection, or within a radius
  around you, in one key press.
- Outlines, floating labels and a content preview, with configurable range and limits. Labels never
  cover each other or the HUD: the container under the crosshair wins, then the nearest. Empty
  containers say so, and containers that were never scanned say "open once to scan".
- The container overview lists contents, sync state and age, and can unmark or flash a container.

**Block Swaps**

- Persistently swap a material of a placement (for example a door wood type) for one you have.
  The ghost blocks, the material list and the HUD follow the swap; the .litematic file never changes.
- Swap a whole wood or stone type in one step (oak to spruce for planks, stairs, slabs, fences,
  doors and more).
- The editor shows how many of each block the schematic needs, and the block picker lists blocks
  of the same shape first and marks replacements that lose block properties.

**Sharing** *(needs the mod on the server)*

- Share a placement as a server project; members download it, select it and see moves, schematic
  replacements, block swaps and container changes live.
- Roles (Viewer, Supplier, Editor, Manager, Owner) and every capability as its own switch.
  Managers cannot change other managers; only the owner or an admin can.
- Server access per project: Hidden (members only, location never sent), request only, or public
  viewer, supplier or editor.
- Project status (Planning, Collecting, Ready to Build, Building, Paused, Blocked, Completed).
- Deliveries: ask a member to bring an amount of a material. Items they put into a tracked
  container count automatically, and everyone sees their own open deliveries in the HUD.
- History of the last 100 changes with names ("Sam swapped all Oak → Spruce (6 block types)."),
  and contribution totals per member.

**Notifications**

- Messages appear as small dark pop-ups that keep clear of the screen: in the menus at the top
  right next to the tabs, while playing in the middle of the right edge (away from minimaps, the
  hotbar, chat and the HUD). Position, offset, size, width, duration and how many show at once are
  settings, and pop-ups move out of the way of the HUD and the container preview.
- Choose what you get in **Settings > Notifications**: each kind of team activity on its own
  switch, only your own deliveries, your own changes, a sound when something is for you, pop-ups,
  chat or both for team activity, and confirmations or only problems for your own actions.
- Each project can follow those settings or have its own choice per kind (**Notifications...** on
  the project page).

## Requirements

**Client**

- Minecraft 26.3, Fabric Loader 0.20.1 or newer
- [Litematica](https://modrinth.com/mod/litematica) 0.29.x and [MaLiLib](https://modrinth.com/mod/malilib) 0.30.x
- Java 25

**Server** *(optional, unlocks sharing)*

- A Fabric server with the same Logisticmatica version as the clients. The server side does not
  need Litematica or MaLiLib.

The Fabric API modules Logisticmatica uses and fabric-permissions-api are bundled in the jar.

Clients and server must run the same protocol version. A client on another version gets a clear
message, and every local feature keeps working.

## Menu

Open Litematica's menu and press **Logisticmatica**, or bind **Open Menu**. The menu shows which
project you are working on and its progress, and explains each entry. Start with **Projects** and
click a project to select it; the material list, block swaps and HUD then follow that project. The
tab row at the top switches between Menu, Projects, Materials, Containers, Swaps and Settings.

A shared project has five tabs: **Overview** (status, select or download, notifications, placement
and files), **Members**, **Containers**, **History** and **Deliveries**.

**Settings** has one tab per group: General, HUD, Containers, Notifications, Colors and Hotkeys.
Esc goes back one screen; **Esc Closes All Menus** in General closes everything at once instead.

## Hotkeys

No hotkey is bound by default. Set them in **Logisticmatica > Settings > Hotkeys**: Open Menu,
Open Material List, Open Projects, Open Container Overview, Open Block Swaps, Cycle HUD Page,
Toggle HUD, Mark Container, Mark Area and Clear Waypoint.

## Server permissions

All nodes work with LuckPerms or any other fabric-permissions-api provider.

| Node | Default | Allows |
|---|---|---|
| `logisticmatica.share.create` | everyone | Share a placement as a server project |
| `logisticmatica.share.invite` | everyone | Invite players to own projects |
| `logisticmatica.share.public` | everyone | Make a project public |
| `logisticmatica.share.request` | everyone | Request access to other projects |
| `logisticmatica.max_projects` | 64 | Option (meta) value: projects per player |
| `logisticmatica.admin` | operators | Manage every project and use every command |
| `logisticmatica.command.<name>` | operators | One admin command, see below |

Project roles control Logisticmatica data only. They never bypass vanilla rules or claim and
protection mods for building or opening containers.

## Admin commands

| Command | Node |
|---|---|
| `/logisticmatica diagnostics` | `logisticmatica.command.diagnostics` |
| `/logisticmatica projects [player]` | `logisticmatica.command.projects` |
| `/logisticmatica cleanup` | `logisticmatica.command.cleanup` |
| `/logisticmatica backup list` | `logisticmatica.command.backup` |
| `/logisticmatica backup restore <n>` | `logisticmatica.command.backup` |

`cleanup` removes unused schematic files and container marks outside their project dimension.

## Server configuration

`config/logisticmatica-server.json` is created on first start:

| Key | Default | Meaning |
|---|---|---|
| `maxProjectsPerPlayer` | 64 | Projects one player may own (per-rank override: `logisticmatica.max_projects`) |
| `maxProjectsTotal` | 1024 | Projects on the whole server |
| `storeBackups` | 3 | Rotating copies of `projects.json` |
| `backupIntervalHours` | 6 | Time between backups while the server runs |

The server keeps its data in the world at `data/logisticmatica/`. A damaged `projects.json` is kept
as a copy and the newest readable backup is loaded. Clients keep their settings in
`config/logisticmatica.json` and their data in `config/logisticmatica/`.

See [`docs/sharing-protocol.md`](docs/sharing-protocol.md) for protocol and security details.

## Building from source

```bash
./gradlew build
```

Requires JDK 25. The jar is written to `build/libs/`.

## Architecture

Logisticmatica ships as one jar that behaves differently per side:

- **Client**: builds on Litematica and MaLiLib for the material list, HUD, container tracking and
  world rendering. Files are written in the background, so saving never stalls the game.
- **Server**: a Litematica-free component that owns shared projects, enforces permissions and
  drives live sync. Schematic uploads and downloads are processed off the server thread, and
  container scans run within a fixed tick budget.

## Credits

- [Litematica](https://github.com/sakura-ryoko/litematica) and
  [MaLiLib](https://github.com/sakura-ryoko/malilib) by *masa* & *sakura-ryoko*: the schematic
  engine this add-on builds on (LGPL-3.0).
- [Syncmatica](https://github.com/sakura-ryoko/syncmatica) by *nnnik*, *samipourquoi* &
  *sakura-ryoko*: the placement-sync groundwork the server component is based on (CC0-1.0).
- [fabric-permissions-api](https://github.com/lucko/fabric-permissions-api) by *Lucko*: the
  permission backbone.

## License

[LGPL-3.0-only](LICENSE).
