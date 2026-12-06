# NeptunCore (ein Plugin, ein Quellcode)

Baut **eine** JAR: `target/NeptunCore.jar` (GitHub: Actions -> Build NeptunCore -> Artifacts).

Module (alle in `plugins/NeptunCore/config.yml` ein-/ausschaltbar, Neustart noetig):
neptun, worth, ah, trade, social, unknownkiller, minisk, chatitem, messages (/nm), whitelist (/ncw),
access, book, chat, crates, guard, tab, simpleverse, worlds, **clans**, **pets**, **pvp**, **koth**.

## Welten (SimpleVerse)
Jede Welt hat einen eigenen Ordner: `plugins/NeptunCore/simpleverse/worlds/<name>/`.
Der Ordnername ist der Weltname und damit der Name fuer `/sv <name>`.

1. Ordner anlegen, z.B. `pvp`, und die Map hineinkopieren (level.dat, region, data, datapacks, ...).
2. Konsole: `/mv scan` (oder Server neu starten). Die Welt wird importiert und geladen.
3. `/sv pvp`

Nether/End: Ordner `<welt>_nether` bzw. `<welt>_the_end` (oder `<welt>_end`) nennen. Sie gehoeren dann
automatisch zu `<welt>`: gleicher Chat, gleiches Inventar/OP/Gamemode, gleiche Tab-Liste.
Das neue Paper-26-Format (`dimensions/minecraft/overworld|the_nether|the_end`) wird erkannt.
Pro Welt liegt dort auch eine `tab.yml` (eigene Tab-Liste und Seitenleiste).

## Tab
`plugins/NeptunCore/tab/config.yml`: Gruppen (LuckPerms, Berechtigung `group.<name>`), Prefix, Sortierung,
Header/Footer, Seitenleiste. Pro Welt: `simpleverse/worlds/<welt>/tab.yml`. `/ntab reload`, `/ntab board`.

## PvP
`/duel <Spieler>`, `/duel accept|deny`, `/party create|invite|accept|leave|kick|disband|duel`, Admin: `/pvpadmin`.
Nach einem Kill: echter Tod, nichts droppt, Inventar von allen Beteiligten leer, nach 5 s Teleport zum Spawn,
danach Map-Reset. Bereiche: `/pvpadmin pos1`, `pos2`, `area create <name>`, `area spawn1|spawn2 <name>`, `setspawn`.
Wo die Regel ohne Duell gilt: `pvp/config.yml` -> `scope.everywhere.worlds` (`*` = alle Welten).

## KOTH
`/koth menu` (alles per Menue), `/koth create <name>`, Belohnungen und feste Startzeiten (`/koth schedule`).
Ort festlegen ohne Wand, mit Koordinaten und Weltname:
- `/koth world <koth> <welt>`  verbindet den KOTH mit einer Welt per Name, z.B. `/koth world hill pvp`
- `/koth coords <koth> <x1> <y1> <z1> <x2> <y2> <z2> [welt]`  setzt den Bereich, z.B. `/koth coords hill 0 60 0 10 70 10 pvp`
- Alternativ mit Wand: `/koth wand`, dann `/koth setregion <koth>`
Platzhalter fuer Tab/Sidebar: `%koth_<name>_status%`, `%koth_<name>_time%`, `%koth_<name>_next%`.

## Crates
`/ncrates` oeffnet das Menue. Alles ist in `plugins/NeptunCore/crates/config.yml` anpassbar (Texte, Menues, Knoepfe, Slots).
- **Items hineinziehen:** im Belohnungs-Menue ein Item im eigenen Inventar anklicken (oder vom Cursor aufs Menue legen).
- **Keys:** Item-Key, virtueller Key (Zaehler) oder beides (Modus pro Crate). Beliebiges Item als Key waehlen (hineinziehen).
  `/ncrates key give|take|set <Spieler> <crate> [menge] [virtual|item]`, `/ncrates keys` zeigt die eigenen virtuellen Keys.
- **Partikel ansehen:** in der Partikel-Liste Linksklick = Vorschau vor dir, Rechtsklick = auswaehlen. Dazu Form, Farbe, Radius, Hoehe, Dichte, Tempo.
- **Zauberstab:** `/ncrates wand [crate]` (Rechtsklick auf Block = Crate dorthin, Schleichen+Rechtsklick = entfernen).
- Platzhalter (PlaceholderAPI): `%ncrates_keys_<crate>%`, `%ncrates_keys_total%`.
- KOTH-Belohnung "Crate key" benutzt `ncrates key give` (siehe `koth/config.yml` -> `crate-key-command`).

## Welten
- `/mv setspawn [welt]`  Spawn der Welt = deine Position (auch in einer anderen Welt, z.B. in `pvp` stehen und `/mv setspawn pvp1`).
- `/mv enter <welt>`  in die echte Welt (zum echten Spawn dort), auch wenn ihr Spawn woanders liegt. `/mv setspawn <welt> reset` setzt den Spawn zurueck.
- `/mv connect <welt> <welt>` / `/mv disconnect <welt> <welt>`  verbindet Welten: gleicher Chat, Join/Leave, Tab, Inventar, OP, Gamemode.
- `/mv respawnpoint [welt] [setspawn]` oder `/mv <welt> respawnpoint setspawn`  Respawn nach dem Tod (Bett/Anker gewinnt).
- `/sv <welt>`  zum Spawn oder zum letzten Logout (`/mv <welt> alwaysspawn` bzw. `lastlogout`).
- `/nworld`  Menue: Features pro Welt an/aus (pvp, clans, koth, homes, spawn, rtp, shop, ah, trade, pets, social, crates).
  Beispiel: pvp nur in `pvp`, kein Home in `survival`. Hardcore-Welten haben standardmaessig alles aus. Globale Standardwerte im Menue.
  Umgehen: Berechtigung `neptun.worldfeatures.bypass`.

## Neu: Portale, Spawn, Lobby, Plugins pro Welt
- `/mv portal <name> setspawn` Ausgang des Portals = deine Position (auch in einer anderen Welt, z.B. in `pvp` stehen, Portal nach `pvp1`).
  `/mv portal <name> reset` = wieder Spawn/letzter Logout der Zielwelt.
- `/setspawn` und `/mv setspawn` gelten fuer die ganze Welt-Gruppe (Overworld + Nether + End): dort ist der Spawn.
- `/mv joinlobby on|off` (oder `join-lobby` in simpleverse/config.yml): beim Einloggen immer in der Lobby (`/setlobby`).
- Wechselt man die Welt-Gruppe (`/sv`, Portal, `/mv tp`), steht in der alten Welt "left the game", in der neuen "joined the game".
  Aus- und Einloggen sieht nur die eigene Welt-Gruppe.
- Nether/End erreicht man nur mit `/mv admin tp <welt>`; `/tp`, `/mv tp`, `/mvtp` gehen nur zu Hauptwelten.
- SimpleVerse schweigt (Teleport-, Lobby-, "closed"-Meldungen weg). Wieder an: `messages: true` in simpleverse/config.yml.
- `/nworld` -> Welt -> "Other plugins": jedes installierte Plugin (z.B. Essentials) pro Welt an/aus, plus "All ON/OFF".
  Auch jedes NeptunCore-Modul einzeln (NeptunCore/chat, NeptunCore/simpleverse ...). Gilt auch fuer OPs (Umgehen nur ohne OP mit `neptun.worldfeatures.bypass`).
- `/nchat`: Spam-Schutz und Wortfilter gelten auch fuer OPs.
- Hardcore: nach dem Tod Lobby, Sperre bis `/death reset <name>` (auch fuer OPs). Revive-Zeit im Menue `0` = nur per Reset.


## Hardcore (/nrules)
Hardcore an = echte Hardcore-Herzen in der Welt (Spieler sehen sie nach Weltwechsel/Rejoin). Beim Tod: Survival in der Lobby,
kein Spectator, kein Timer. Eine Nachricht: "You died. You have to wait ... until you can play again." Dieselbe Nachricht kommt,
wenn man zu frueh wieder in die Hardcore-Welt will. `/nguard revive <Spieler>` hebt die Sperre auf.

## Hinweise
- `worlds` ist standardmaessig AUS (ueberschneidet sich mit `simpleverse`).
- Alte Einzel-JARs muessen entfernt werden.
- Gebaut gegen Paper 1.21.x API, laeuft auf neueren Paper-Versionen.
