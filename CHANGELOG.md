# Changelog

## 0.2.2

A walk through every menu as a player, plus a second test with a dedicated server and two players.
Same requirements and the same sharing protocol (v8) as 0.2.0 and 0.2.1, so all three work
together. Saved settings are kept; options that moved to the new Notifications group are carried
over.

### New

- **Pop-ups instead of messages over the screen.** Logisticmatica's messages are small dark
  pop-ups with a colored edge (blue info, green done, orange warning, red error). In the menus they
  sit at the top right next to the tab row, while playing in the middle of the right edge, away
  from minimaps, the hotbar, chat and the HUD. They move out of the way of the HUD and the container
  preview, wait while a chest is open, and repeats are merged ("×3").
- **Settings > Notifications**, a new tab with everything about messages:
  - one switch per kind of team activity (placement, schematic, block swaps, container marks,
    items put in or taken out, status, members and access, deliveries)
  - Only My Deliveries, Show My Own Changes, Sound When It's For Me, Team Activity (pop-up, chat,
    both or off), Confirmations (everything or only problems), Connection Message and Repeat Pause
  - pop-up position (middle right or left, top right, center or left, above the hotbar, bottom
    right), offset, scale, width, duration, how many show at once and the background color
- **Per-project notifications** show for every kind whether it follows the global setting or has
  its own choice for this project. "Use Global Settings" drops all own choices, "Global Settings..."
  opens the Notifications tab.
- **History says what was swapped**: "Sam swapped Oak Door → Birch Door.", "Sam swapped all Oak →
  Birch (6 block types).", "Sam undid all swaps." instead of "changed the substitutions".
- **Esc Closes All Menus** (General): off by default, so Esc goes back one screen.

### Changed

- Substitutions are called **Block Swaps** everywhere (tab "Swaps"), assignments are
  **Deliveries**, and "focus" is **Select** ("Download & Select", "Deselect").
- The project overview is ordered by what you do: status, then Select or Download & Select, then
  Notifications..., then a "Placement and files" row (Placement Settings..., Re-download, Save as
  File, Replace Schematic...). Buttons you cannot use are hidden instead of explained.
- The material list has a column header ("Material", "have / still needed" or "have / total"), a
  hover text on every button, and is titled "Materials - <name>". Block Swaps moved to the tab row
  only.
- Clearer button names: "HUD: On/Off", "Sort & Filter...", "Copy Missing", "Invite a Player...",
  "Open Container List", "Hide/Show All Outlines & Labels".
- The delivery editor shows "Type an item ID or pick one below" while the item field is empty.
- Back buttons are in the same place (bottom right) on every screen.
- The family swap confirmation says how many block types had no match in the new family.

### Fixed

- The shared "collected" progress could drop to 0 % when a member's material list was still
  refreshing or their inventory had not been counted yet; reports are counted fresh and skipped
  while refreshing.
- Several quick swaps by one player merged into a single wrong history line ("and 8 more").
- Long swap lists were cut off in the history; they are stored compactly and always end on a whole
  pair.
- Other members no longer get a "Refreshing materials..." message every time a project changes;
  it only appears for your own Refresh button.

## 0.2.1

Fixes from an in-game test with a dedicated server and two players. Same requirements and the same
sharing protocol (v8) as 0.2.0, so 0.2.0 and 0.2.1 work together.

### Fixed

- Substitutions are applied again after rejoining a world. Litematica restores saved placements
  without going through the normal schematic loading, so the ghost and the material list showed the
  original blocks until the substitutions were changed.
- The shared progress in the project list no longer depends on who reported first: a second
  member's report within 10 seconds was dropped and never sent again.
- The substitution editor and the family swap count the blocks of schematics loaded from a file
  (they showed 0).
- Mark Area ignores Litematica's untouched default selection (one block at 0, 0, 0), which made it
  find nothing; it uses the radius around you instead and says where it looked.
- In single-player, marked containers are read from the world every second, so they count without
  being opened.
- The family swap confirmation, and the "pick a project first" hints, were lost when the screen
  changed and are shown now.
- Percent signs in the progress line of the project details no longer break the text.
- A container that was never scanned says "open once to scan" instead of "empty".
- "Refreshing materials" is shown once per refresh.

### Changed

- The menu shows which project you are working on with its progress, and a short explanation next
  to each entry. Projects comes first. Material List and Substitutions open the project list with a
  hint when no project is selected.
- Settings are split into tabs: General, HUD, Containers, Colors and Hotkeys. Option names are in
  Title Case.
- Container labels no longer cover each other or the HUD; the container under the crosshair wins,
  then the nearest.
- The HUD has a small "have / left" (or "have / total") caption above the amounts. New defaults:
  show what is left to place, hide finished materials, 12 rows per page. Saved settings are kept.
- The assignee reads "Alex asked you to bring ..." instead of their own name.
- Dimensions are shown as "Overworld", "Nether" and "End" instead of ids.
- Clearer texts for the family swap ("block types", "blocks in this schematic") and the status
  button.

## 0.2.0

Requires Minecraft 26.3, Fabric Loader 0.20.1, Litematica 0.29.x and MaLiLib 0.30.x. The sharing
protocol is now **v8**: server and clients must be updated together. A client on another version
gets a clear message instead of a kick, and all local features keep working.

All texts are English now; the German translation was removed.

### New

- **Material locations**: hover a material to see how much is in your inventory and in which
  tracked containers, nearest first. Left-click highlights those containers.
- **Waypoint**: right-click a material to get an arrow and the distance to the nearest container
  holding it in the HUD. A hotkey clears it.
- **Amount formats**: plain, stacks or shulker boxes (`2 SB + 5 st + 12`).
- **Export**: copy the missing materials to the clipboard or save the list as CSV.
- **Progress**: built and collected percentage in the HUD; shared projects show it in the project
  list for every member.
- **Wood and stone type swap**: replace a whole family (planks, stairs, slabs, fences, doors and
  more) in one step. The substitution editor shows the needed count per block, and the block picker
  lists same-shape blocks first and marks replacements that lose properties.
- **Hidden projects**: only members see them, and the location is never sent to others.
- **Activity log**: the last 100 changes per project with names, plus contribution totals of what
  each member deposited or took.
- **Delivery assignments**: ask a member to bring an amount of a material. Deposits into tracked
  containers count automatically; the HUD lists your open deliveries.
- **Mark Area**: mark every container in the Litematica selection or within a radius in one go.
- **Container overview**: unmark directly; the list can be limited to one project.
- **Configurable range and limits** for outlines and labels; the nearest containers win.
- **Admin commands** `projects`, `cleanup` and `backup list/restore`, each with its own
  permission node.
- **Permission nodes** `logisticmatica.share.create`, `.invite`, `.public` and `.request` (allowed
  for everyone by default) and the `logisticmatica.max_projects` option for per-rank limits.

### Fixed

- A damaged `projects.json` no longer loses projects: it is kept as a copy, the newest of three
  rotating backups is loaded, and file cleanup is blocked until an admin checks.
- Unused schematic files are removed on the server and in the client cache.
- Schematic uploads and downloads no longer run on the server thread.
- Unknown packet ids from other versions no longer kick the player.
- Marking containers no longer makes simultaneous moves or status changes of other players fail
  as "stale"; repeated quick clicks no longer roll changes back.
- Moving a shared placement that is not focused is sent to the server.
- Containers can only be marked in the project dimension; marks left in another dimension after a
  move are removed.
- Projects without read access no longer reveal their coordinates.
- The per-player project limit and the server-wide limit are separate and configurable.
- Rejected or rate-limited actions report an error instead of disappearing.
- Upload data is released right after a failed project creation.
- Managers can no longer demote or remove other managers.
- Marking a container that belongs to another schematic moves it over instead of unmarking it.
- Empty containers stay "synced" after a restart and the preview says "empty".
- The container overview search finds empty containers by schematic name.
- Labels show the nearest containers instead of arbitrary ones.
- The substitution editor is read-only without the permission and says why.
- Damaged client files are kept as a copy and skipped entry by entry instead of failing.
- Substitutions use the same schematic key as containers; old entries are migrated.

### Changed

- The project details screen has tabs (Overview, Members, Containers, History, Assignments) and
  scrolls; status and server access are chosen from a list; removing members, leaving and ending
  sharing ask for confirmation.
- Notifications name the player and project, skip your own actions and respect a cooldown.
  The invitation names who invited you and to which project.
- No chat message on join unless "Show connection messages" is on.
- The HUD stays visible with the chat open (configurable), has a fixed width and a translated header.
- `hudOnlyMissing` is now `hudHideBuilt` and `hudHideComplete` is now `hudHideSupplied`; old values
  are carried over. The container highlight color is used again.
- Java package and Maven group are now `com.logisticmatica`.

### Performance

- HUD rows, container labels and highlights are cached instead of rebuilt every frame.
- Container and substitution files are saved in the background and batched.
- The container contents cache evicts the least recently used entry.
- Network payloads are copied once.
