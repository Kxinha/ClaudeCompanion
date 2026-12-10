# Claude Companion

Talk to [Claude Code](https://code.claude.com/docs/en/overview) from the Minecraft chat.

Claude becomes your in game guide and servant. It sees where you are, what you carry and what is around you, it knows the recipes and mods of your pack, and it can run any command with operator power. It also keeps the same persistent memory it has in your normal `claude` sessions, so it remembers you between worlds.

Since 1.20.0 it **holds its own in a Nether fortress**. Against wither skeletons it keeps the shield up and only swings right after they strike, turns to the one closest, and in a crowd walls itself into a two high nook they cannot enter. It never kills a blaze over lava (the rod would burn), picks rods up before fireball fire burns them, runs the last stretch to its shelter by the spawner, punches out fire, and keeps a gold piece on so piglins stay calm. `barter` now trades with every free piglin at once.

Since 1.19.0 the companion **has every step to finish vanilla Minecraft on its own** (each step tested on its own, not yet one full run). It gets obsidian by pouring water on lava, builds and lights a Nether portal, walks through portals, finds a Nether fortress and hunts blazes from a small shelter it builds next to the spawner, throws eyes of ender to find the stronghold, fills the End portal, and fights the Ender Dragon: it shoots the crystals with a bow (lobbed arrows for the tall towers, breaking only the iron bars in the way for caged ones), wears a carved pumpkin against endermen and saves itself from long falls with a water bucket.

Since 1.18.1 it also **mixes alloys** (bronze and every other TFC and TFG alloy) by TFC's own percentages, melts a solid vessel again in the forge before casting, welds or smiths several pieces in a row and makes its own metal anvil.

Since 1.18.0 the companion **does TerraFirmaCraft metallurgy**. It fills a ceramic vessel with ore, melts it in a pit kiln, pours the liquid metal into molds and breaks the ingots out, burns charcoal in a pit, builds and lights a charcoal forge, heats metal in it, welds double ingots and smiths tool heads on an anvil by planning the hammer steps that meet the recipe rules.

Since 1.17.0 the companion **uses any mod's screens** like a player: it opens a block's GUI, reads its slots and values, puts items in, takes them out, clicks slots and presses buttons, so workbenches, machines, barrels and the like all work through the mod's own rules.

Since 1.16.0 the companion **plays the TerraFirmaCraft Stone Age** (TerraFirmaGreg Modern and other TFC packs) by itself. It picks up loose rocks and knaps stone tool heads and clay pottery, cuts grass with a knife for straw, builds and lights firepits, cooks raw food on them, drinks from lakes and rivers, fires pottery in a pit kiln, and keeps an eye on thirst and body temperature.

Since 1.15.0 you can **watch the companion play through its eyes** with `/claude bot watch`. Sneak to come back where you were.

Since 1.14.0 it **plans with you**. It works out the whole crafting tree of an item down to raw materials, counting what you carry and what sits in chests near you, says where each raw material comes from (ore heights and biomes, mob drops, chest loot), which machines process an item, what the machine you look at holds and is doing, and gives the next step of a goal or quest one at a time. It can also open the official Modrinth page of an installed mod, matched by its jar.

Since 1.13.0 it **reads mods instead of guessing**. Ask about any item or machine and it reads what the mod itself says (tooltips, descriptions, Create Ponder scenes, JEI info, Patchouli, Modonomicon and AE2 guide pages), the recipes, the quests and how this pack configured it, and tells you where each fact came from. Heracles quest books are read too.

Since 1.12.0 Claude **understands modpacks**. It reads the FTB Quests book with your progress, the in game guide books (Patchouli, AE2 and other markdown guides), what each mod says about itself and what it adds, and the pack's own KubeJS changes, so "what do I do next?" gets an answer from the quests you can do right now.

Since 1.2.0 Claude can also **join as a second player** with `/claude spawn`. The companion walks, mines, crafts, smelts, fights and chats with you in survival, without commands, and works on goals by itself, like "get every advancement". You pick its model and reasoning effort in game.

```
<you>      @claude where can I find diamonds around here?
  » scanning blocks (diamond_ore)
[Claude]   Closest diamond ore is 14 blocks below you at 112 -58 -40, dig down next to the lava pool.
```

```
<you>      /claude goal get Stone Age, Getting an Upgrade and Acquire Hardware
[Claude has made the advancement [Stone Age]]
[Claude has made the advancement [Getting an Upgrade]]
[Claude has made the advancement [Acquire Hardware]]
<Claude>   Stone Age, Getting an Upgrade and Acquire Hardware done!
```

| Minecraft | Loader | Jar |
|---|---|---|
| 1.20.1 | Forge 47.x | `claudecompanion-forge-1.20.1-<version>.jar` |
| 1.20.1 | NeoForge 47.1.x | same Forge jar |
| 1.20.1 | Fabric (needs Fabric API) | `claudecompanion-fabric-1.20.1-<version>.jar` |
| 1.20.1 | Quilt (needs QFAPI) | same Fabric jar |
| 1.21.1 | Forge 52.x | `claudecompanion-forge-1.21.1-<version>.jar` |
| 1.21.1 | NeoForge 21.1.x | `claudecompanion-neoforge-1.21.1-<version>.jar` |
| 1.21.1 | Fabric (needs Fabric API) | `claudecompanion-fabric-1.21.1-<version>.jar` |
| 1.21.1 | Quilt (needs Fabric API) | same Fabric jar |

Download the jars from the [GitHub releases](https://github.com/Kxinha/ClaudeCompanion/releases) or the [GitLab releases](https://gitlab.com/kxinha/ClaudeCompanion/releases).

## What you need before installing

The mod does not contain Claude. It starts the **Claude Code CLI** that is already installed on the computer running the world, so this must work first.

1. **Linux.** This is the tested platform. macOS will probably work, Windows is untested.
2. **Claude Code CLI installed and logged in.** Install it following the [official guide](https://code.claude.com/docs/en/setup), then open a terminal, run `claude` once and finish the login (Claude Pro or Max subscription, or an Anthropic API key).
3. **Check it works without a terminal prompt.** This command must print an answer:
   ```
   claude -p "say hi"
   ```
   If it asks you to log in or fails, fix that first. The mod cannot answer login prompts.
4. **`claude` must be findable.** The mod looks in `PATH`, `~/.local/bin/claude` and `~/.claude/local/claude`. If yours is somewhere else, set `claudeCommand` in the config.
5. **The CLI runs where the world runs.** In singleplayer that is your own PC. On a dedicated server, Claude Code must be installed and logged in on the server machine, under the user that runs the server.

Every message you send to Claude uses your own Claude plan or API credits, the same as a message in the terminal.

## Install

1. Install the loader for Minecraft 1.20.1 or 1.21.1 (Forge, NeoForge, Fabric or Quilt).
2. Fabric needs [Fabric API](https://modrinth.com/mod/fabric-api). Quilt 1.20.1 needs [QFAPI](https://modrinth.com/mod/qsl). QFAPI has no 1.21.1 release, so on Quilt 1.21.1 use the normal Fabric API instead.
3. Put the jar that matches your Minecraft version and loader in your `mods` folder. On NeoForge 1.21.1 use the NeoForge jar, on NeoForge 1.20.1 use the Forge jar.
4. Start the game, open a world and type `@claude hello` in chat.

**Updating.** Since 1.21.0 the mod tells you in chat when a new version is out. Click **[Update now]** or type `/claude update`. It downloads the jar for your loader and Minecraft version from GitHub (or GitLab), checks its SHA-256 and swaps the old jar when you close the game.

Players who join your world do not need the mod. Only the side that hosts the world needs it.

## Using it

| You type | What happens |
|---|---|
| `@claude <message>` or `@c <message>` | Private message to Claude, hidden from the public chat |
| `/claude <message>` | Same thing as a command |
| `/claude new` | Start a new conversation (memory stays) |
| `/claude stop` | Cancel the current request and the queue |
| `/claude status` | Show whether Claude is busy, the model and the effort |
| `/claude model <opus, sonnet, haiku, fable, default>` | Pick the model, saved to the config |
| `/claude effort <low, medium, high, xhigh, max, default>` | Pick the reasoning effort, saved to the config |
| `/claude update` | Download and install the newest version, used the next time the game starts |
| `/claude help` | Short help in game |

While Claude works you see `Claude is thinking... 5s` above the hotbar, and every action shows up as a gray line in chat. The conversation continues across messages and game restarts, stored per world in `<world>/claudecompanion/sessions.properties`.

Claude replies in the language you write in.

## Companion bot

`/claude spawn` adds Claude to the world as a real survival player (a fake player, like the ones Carpet makes, with its own inventory, health, hunger, deaths and advancements). It is a separate Claude conversation from the `@claude` guide, with its own model, effort and memory.

| You type | What happens |
|---|---|
| `/claude spawn [name]` | Calls your companion (default name `Claude`). It joins next to you |
| `/claude despawn` | Sends it away. Inventory, position, notes and memory are kept |
| `/claude goal <text>` | Gives it a goal it works on by itself, for example `get every advancement` |
| `/claude goal pause`, `resume`, `clear` | Pauses, continues or removes the goal |
| `/claude bot model <sonnet, haiku, opus, fable, default>` | Picks its model, saved to the config |
| `/claude bot effort <low, medium, high, xhigh, max, default>` | Picks its reasoning effort, saved to the config |
| `/claude bot status` | Where it is, what it is doing, its goal and whether it is thinking |
| `/claude bot stop` | Stops what it is doing and pauses the goal |
| `/claude bot follow`, `stay` | Walk behind you now, or wait where it is |
| `/claude bot guard`, `guard off` | Bodyguard mode: it stays with you and attacks any monster that comes near you, on its own |
| `/claude bot watch`, `watch off`, `watch <name>` | See the game through its eyes (spectator camera locked on it, its health, food and current action in the action bar). Sneak or `watch off` brings you back to your own game mode and spot. `<name>` watches another player's companion |
| `/claude bot new` | Fresh conversation for the bot (its notes and memory stay) |
| `/claude bot skin <claude, none, player name>` | Changes its skin: the Claude skin (default), the default look, or a copy of any Minecraft player's skin |

All of these show up with tab completion.

**Talking.** Just write in the normal chat. When you are the only person online, the companion hears everything you say. With other people online, start with its name or `@bot`. It answers in public chat like any player, in your language. Messages starting with `@claude` still go privately to the guide.

**Playing.** The companion has no commands and no cheats. Everything comes from its own hands: it finds a path (digging through natural blocks and swimming when needed, never through builds), mines with the best tool it has and picks up the drops, crafts at a crafting table (making and placing one from its own wood when none is near), smelts in furnaces, opens chests, places and breaks blocks, builds walls, floors and roofs, explores to find what it needs, uses items, beds, doors and buttons, feeds and breeds animals, and hunts mobs. By reflex it eats when hungry and puts on better armor. When you sleep it takes a short nap out of the world so the night can be skipped.

**Fighting.** Fights are handled by the mod itself every tick, not by Claude, so they are as fast with `haiku` as with `opus`. The companion holds its best weapon (by damage per second, so a sword beats an axe and anything beats fists), runs straight at the target when the ground is safe, and jumps before each swing so the hit lands as a critical hit. On its own it fights monsters that go after it or you, the mob that just shot or hit it, and monsters you are hitting. It runs from creepers about to blow and from Wardens, leaves iron golems alone, and when its health is low it backs off to eat before going back in. After a kill it picks up the loot. It tells Claude when it has no weapon, so the first thing it makes is a sword.

With a bow and arrows it shoots creepers, skeletons, flying mobs and anything it cannot walk up to. It aims with the arrow drop and where the mob is going, draws to full power, and when a creeper gets close it sprints off to about 10 blocks and turns to shoot again, like a player. A shield it carries goes to its off hand by itself. It comes up between sword swings and a moment before a skeleton lets go of its arrow, and it goes down again right after so the companion keeps walking at full speed. It also faces a creeper behind the shield when it is cornered. While the shield is up it walks at a fifth of the speed, like a player.

**Staying alive.** Its body has reflexes that run every tick, whatever Claude is doing. Under water it keeps track of how far the nearest air is, and once a bit more than half its air is gone, or sooner when the way back is long, it drops what it was doing and swims up (digging through a ceiling of natural blocks if it has to). If an action takes it under water a second time, the action stops and tells Claude to block the water or work from dry land. With low health (4 or less, or 6 or less against a group or a strong mob) it backs off, eats while the monsters are a few blocks behind, and only then fights again. Its status line warns Claude about trouble before it happens: no food, no armor or pickaxe, a tool about to break, a full inventory, night coming, a dark place without torches, air running out.

**Working like a player.** Once `mine` starts on a tree it cuts the whole tree down, branches too, and when the top logs are out of reach it builds a pillar of dirt or cobblestone under them and takes it down again afterwards, so no half trees are left floating. Logs without natural leaves around them (a log house) are never touched. Doors and fence gates on its way open and close again behind it. In dark caves and rooms it places the torches it carries (`botAutoTorch`). It remembers the ground it dug out and `fill_holes` puts it back, bottom up, preferring dirt. `fish` finds open water, stands on the shore, casts with the right angle and reels in on a bite. A failed `place_block` now says which block is in the way and where there is room, instead of making it retry the same spot.

**Remembering places and mistakes.** As it walks around it notes the useful blocks it sees (crafting tables, furnaces, smokers, blast furnaces, chests and barrels, beds, anvils, enchanting tables and the like, modded ones with the same names too) and, for chests it opened, what was inside. The nearest 8 are in its status every turn, so it goes back to the furnace it already has and checks the chest before gathering again, and places that were broken are forgotten. When it makes the very same tool call that already failed, or a tool keeps failing for the same reason, the result tells it so and asks for a different plan instead of a loop of retries.

**Building.** Ask for a house and it calls `build_house`, which builds a cabin like a player would. It has log corner posts standing upright, plank walls with glass windows if it carries glass, and a pitched roof of stairs facing the right way on both slopes, with an overhang, gable ends and a ridge. Houses 11 or more blocks wide get a flat top after 5 roof layers instead of a towering roof. Sizes go from 5x5 to 21x21. It gets its own wood. It cuts whole trees nearby (only real trees with natural leaves, never logs of a cabin or of its own house), crafts the planks, puts its crafting table where the house's table goes and crafts the stairs and a door there. With mixed wood it crafts stairs from each kind, and when stairs run short the rest of the roof gets planks, never a hole. It looks for the flattest open ground in front of it first (little to fill, little to dig, no trees, water or someone else's blocks, including the roof space) and digs out what is left in the way. At the end it takes away any dirt or cobblestone it pillared on to reach the roof. A bed, crafting table, furnace and chest go inside along the back wall, the bed facing the door. If it stops halfway (no trees left, a fight, night), the result gives the exact call to finish it, and blocks already in place are skipped. `style simple` builds the old flat roofed box from the blocks it carries, which is quicker. The house is kept in its place memory as home. `light_area` covers the dark ground around it with torches about 7 blocks apart.

**Getting unstuck.** An action that makes no progress for 45 seconds (it does not move, nothing in its inventory changes, not even tool wear, and its progress counter stands still) stops by itself and says where it got stuck, so Claude picks another way instead of waiting on it. Fishing, smelting and eating wait on purpose and are left alone. Digging now always holds the best tool for the block, also after a fight put the sword in its hand, and with no fitting tool it digs with something that does not wear. After cutting a tall tree it takes down the blocks it pillared and bridged with where it can reach them.

**Connecting the dots.** Its status also lists the ores it can see from where it stands (touching air or water, with the nearest spot), and the warnings point to what it already knows: raw meat in the bag points to the nearest furnace or smoker it remembers, a full inventory to the nearest chest, nightfall to the nearest bed, no food to the animals around. When `craft` fails for missing materials it says where each one comes from (iron ingots from iron ore smelted, string from spiders, and so on), or which remembered chest already has it. After it kills a monster that attacked, it quietly picks up the drops.

**Farming.** The `farm` tool makes and keeps a farm in one call: it harvests grown crops around it, picks up the drops and plants them again, then tills dirt next to water with its hoe and plants carrots, potatoes, wheat or beetroot seeds. With no water nearby but a water bucket, it digs a hole and pours the water in first, from the edge so nothing spills. The farm goes into its place memory, so it comes back later to harvest.

**Screens.** The `screen` tool works the open GUI of any block through the real server side menu, the same clicks a player's client sends. `open` walks to the block, right clicks it and lists every slot of the screen with its index and content, your own inventory range, and the numbers the screen syncs (progress, heat, fuel). `put` moves items from the companion's inventory into one slot with cursor clicks (the slot decides what it accepts), `take` shift clicks a slot out, `click` does any raw click (left, right, shift, swap, throw, pick up all), `button` presses a screen button by id, and `close` closes it. With FastWorkbench installed the crafting result of a workbench is filled in for the companion too.

**TerraFirmaCraft.** When TFC is installed (also inside TerraFirmaGreg Modern) the companion gets five more tools and the Stone Age rules in its prompt, and everything works through TFC's own code, no cheats. `knap` opens the knapping screen with rocks or clay and clicks the right cells for any knapping recipe (stone axe, knife, shovel, hoe and javelin heads, clay jugs, vessels and molds). `firepit` throws a log, 3 sticks and kindling on the ground and lights them with a firestarter it crafts itself. `cook` walks to the nearest firepit, feeds it logs or sticks, relights it when it went out and cooks raw meat one piece at a time. `drink` finds fresh water with open sky and sips until full. `pit_kiln` finds a spot within 8 blocks for a 1x1 hole, puts up to 4 unfired clay items in it, covers them with 8 straw and 8 logs and lights it; `use_block` with item `none` takes the fired pottery out. Its status shows thirst and body temperature (TFC Ambiental) with warnings before they hurt, TFC food is understood (raw, cooked, rotten), grass is cut with a knife so it drops straw, and Falling Trees fells whole trees for it.

**Metallurgy (TFC).** `cast` pours a molten vessel into empty ceramic molds (partly filled ones first) and `cast` with `extract` breaks the solid metal out of full molds. `charcoal_pit` digs a hole, stacks a log pile, lights it and covers it with dirt; after about 18 in game hours a second call digs out the charcoal. `forge` builds a charcoal forge (7 layers of charcoal walled in by stone), lights it and keeps fuel in it, or relights one that is already there. `smith` with `weld` true heats two pieces in the nearby forge and welds them on an anvil with flux; `smith` with a `target` like `pickaxe_head` heats the piece, picks the anvil recipe, plans the hammer steps that end on the recipe's last three rules and hits them, putting the piece back in the forge if it cools down halfway. `alloy` with a metal like `bronze` works out how many of each ore, nugget or ingot it carries go into the small vessel so the melt lands inside TFC's ranges (copper 70 to 80 % and tin 20 to 30 % for bronze), puts them in and says how many ingots it makes; `alloy` with `list` shows every alloy. When the vessel came out of the pit kiln solid (bronze melts right at the kiln's heat) `cast` melts it again in a burning forge next to it, and it only tops up half full molds of the same metal. `smith` takes a `count` to weld or smith several in a row (7 copper double ingots crafted XXX / X / XXX make a copper anvil), keeps the forge fed with charcoal, puts finished hot pieces on the ground and picks them up once cool so its tongs last (TFG wooden tongs wear out after 25 uses), and makes new tongs from a knife and 2 sticks when they break. A TFC workbench counts as a crafting table. `screen open` without a position opens the held item (a vessel), `put` can take items from an exact screen slot with `from`, every item with contents or heat shows them (`144 / 144 mB of Liquid Copper`, `851°C, can work`), and the companion keeps tongs in its off hand so hot metal is not thrown out of its hands (HotOrNot).

**Moving and fighting smarter.** Paths can now cross gaps and get out of pits the way players do. Gaps of one or two blocks it simply jumps, sprinting for the long ones, without spending blocks. Over a wider gap it sneaks to the edge and bridges across with dirt or cobblestone from its bag, and out of a hole it cannot dig or climb it jumps and pillars up, counting the blocks it carries so it never plans more than it has. In a fight it picks targets by danger, not only distance: a creeper close by, the mob that is after it, archers and nearly dead mobs come first, and it only switches when the new target is clearly worse. Without a shield it hits and steps back so zombies do not trade blows with it, and it strafes from side to side when a skeleton is drawing its bow at it. With a sword and good health it sprint hits a creeper early in its fuse, which knocks it back and stops the fuse, and runs once the fuse is too far along. Surrounded by a crowd of monsters, or cornered with nowhere to run, it pillars up, fights from the top where they cannot reach, eats, and comes down once things are quiet or when an archer starts aiming at it.

**Watching it play.** `/claude bot watch` saves your game mode and position, puts you in spectator and locks your camera on the companion, so you see exactly what it sees while it works on its goal. It follows it through deaths and dimension changes. Sneak or `/claude bot watch off` and you are back where you stood, in your own game mode. Your mode and spot are kept in `world/claudecompanion/watch.json`, so a relog or even a server crash while watching still gives them back. While you watch, the companion knows it and does not try to follow you.

**Bodyguard.** Ask it to protect you, or use `/claude bot guard`, and it walks with you and attacks every monster within about 12 blocks of you that can see you, between turns too, without waiting for the monster to pick a target. Endermen are left alone unless angry, creepers only with a bow. `guard off`, `stay` or `stop` with stay ends it.

**Knowing what comes next.** Its status names the next step up the tech tree from what it carries: a table and a wooden pickaxe, stone tools, iron ore and smelting, an iron pickaxe, a shield, iron armor, a bed, diamonds. With no goal it has a clear next move instead of waiting.

**Digging down like a player.** When the place it is going to is far below, it digs a staircase that keeps one direction instead of a straight shaft, so it sees what is under its feet and can walk back up. Caves and slopes that go down for less work are still used on the way. It knows that water follows it into anything it digs next to a river or lake and that digging under water is slow, so it keeps its stairs away from water and never plans more than a few steps with its head under water.

**Hordes.** Against four or more monsters at once it no longer trades blows on the ground, even at full health. It builds a pillar out of their reach (two blocks, or three when a ledge next to it would let a zombie climb closer), steers back over the column when a hit pushes it while it builds, and jump hits the weakest one below with critical hits until they are all dead. It eats and heals up there, comes down only when the area is clear and its health is back, and then takes its own pillar down and gets the blocks back. Three monsters are enough when its health is 14 or less, two when it is nearly dead. Against a Warden it never pillars, since the sonic boom reaches it up there. It runs along a real path to at least 28 blocks away instead of in a straight line into a wall.

**Food around it.** `attack` and `explore` understand `food`, so "attack food" takes the nearest cow, pig, sheep, chicken or rabbit. Looking for a pig with a chicken right next to it now finds the chicken when it is low on food, and when the animal asked for is not around the answer lists the ones that are. Its status names the food animals nearby whenever its food runs low. Starving, it eats rotten flesh or raw chicken instead of refusing them, and when hurt with food under 18 it eats, since health only comes back at 18 or more.

**Less waiting.** Every turn now starts with its full inventory and tool durability next to its status, so it no longer spends the first calls of each turn on `status` and `get_inventory`. `craft` gives up on a crafting table it cannot reach after about 10 seconds and uses one it carries or makes, instead of walking at it for minutes. For the quickest answers keep `botEffort` at `low` or `medium`. With `xhigh` or `max` it thinks for a long time before every move.

**Learning from deaths.** Every death is saved with the cause, the place and biome, the time, what it was doing and what it carried. The last 5 are shown to Claude every turn, so it can see a pattern (no armor, mining at night, skeletons in the open) and avoid it. `botDeathMemory` changes how many.

**Skin.** The companion wears the Claude skin from SkinMC by default (classic arms). Minecraft only draws skins that Mojang has signed, so the mod carries the signed skin data (made through MineSkin), not the picture, and it works offline and on online mode servers. `/claude bot skin <player name>` copies the current skin of any Minecraft account through the Mojang API, and `/claude bot skin none` brings back the default look. Changing the skin makes the companion leave and come back in at the same spot, which is how every client sees the new skin.

**Moving.** It never teleports. It walks, swims and digs everywhere like a player, with no distance limit: long trips are walked leg by leg as chunks load. With a goal it goes wherever the goal needs and stays there between steps. Without a goal it walks back to you a few seconds after it finishes something, unless you told it to stay. `/claude spawn` is the only way to pull it next to you on purpose.

**Goals.** With a goal it keeps working without asking, step by step, and checks `get_advancements` for what is still missing. Long actions run in the background while Claude waits, so it does not think while it walks or mines. When it finishes it tells you and stops. There is no turn limit. It only rests when it has nothing to do, while an action runs, or after errors.

**Modpacks.** It reads the registry, recipes and installed mods of your pack, mines modded ores by tag (`#c:ores/tin`) and crafts modded recipes like any other. Machines with their own interfaces may need `use_block` and chests may need you.

**Cost and speed.** Every turn uses your Claude plan like a message in the terminal, and a goal can mean many turns. `sonnet` with `low` effort is the default and the best mix for playing. `haiku` answers a bit faster but plans worse on long goals. Higher effort makes every turn think longer before it acts, so the companion feels slower, and it does not change fights, which the mod handles. `/claude bot stop` or `/claude goal pause` stops it from using more.

**Saved.** The companion is saved per world in `<world>/claudecompanion/bots.json`. It leaves when you leave and comes back where it was when you join again (only the very first spawn puts it next to you).

The companion's tools:

| Tool | What it does |
|---|---|
| `status` | Its health, food, armor, effects, inventory, current action, goal and notes |
| `chat` | Says something in public chat |
| `go_to`, `follow`, `stop` | Walks to coordinates (any distance, `y` optional), a player or a mob, follows someone, stops |
| `guard` | Bodyguard mode on or off, also when you ask it in chat to protect you |
| `mine`, `collect_items`, `break_block`, `place_block` | Gets and places blocks (whole trees at a time), picks up items |
| `craft`, `smelt` | Crafts (also the planks and sticks a recipe needs), smelts and cooks |
| `attack` | Hunts mobs within 64 blocks with its best weapon and jump hits, then picks up the loot. `food` takes the nearest food animal |
| `explore` | Walks in a direction until it finds a block or mob (`looking_for`, or `food` for any food animal), and reports biomes, mobs and ores seen |
| `build_house` | Builds a whole cabin at once on the flattest open ground nearby (clearing, floor, log posts, walls, glass windows, stair roof, door, bed, table, furnace, chest, torches), sized 5x5 to 21x21, cutting trees and crafting the wood it needs |
| `farm` | Harvests and replants grown crops, tills dirt next to water and plants seeds, carrots or potatoes; with a water bucket it makes its own water hole |
| `light_area` | Places torches on dark ground around it, spread out, so monsters stop spawning near the base |
| `fish` | Fishes from the shore of open water nearby until it caught the number of fish asked for |
| `fill_holes` | Fills the holes it dug nearby with dirt or cobblestone, bottom up (open to the sky, or also tunnels) |
| `build` | Places up to 512 blocks between two corners as a fill, hollow box, walls, floor or roof, or at any list of `positions` (stairs, arches, letters) |
| `eat`, `equip`, `give` | Eats, equips, gives or drops items |
| `use_item`, `use_block`, `use_entity`, `container` | Right click on air, blocks and entities, chest deposit and withdraw |
| `wait`, `set_goal`, `finish_goal`, `set_notes` | Waits for news (up to 50 seconds per call), manages its goal and its own notes |

It can also read the world with `get_inventory`, `scan_area`, `get_nearby_entities`, `get_block`, `search_registry`, `get_recipes`, `list_mods`, `get_world_info` and `get_advancements`, and learn the pack with `get_quests` (its owner's quest progress by default), `about_mod`, `about_item`, `read_config`, `study_mod`, `read_guide`, `craft_tree`, `what_processes`, `where_to_find`, `next_step` and `mod_page`.

## What Claude can do in your world

The mod gives Claude these tools:

| Tool | What it does |
|---|---|
| `run_command` | Runs any vanilla or modded command with permission level 4, as you (`~` and `@s` point to you) |
| `get_player_state` | Position, dimension, biome, facing, block you look at, health, hunger, xp, effects, held items, spawn |
| `get_inventory` | Full inventory with slots, durability and enchantments, optionally the ender chest |
| `scan_area` | Counts or finds blocks around you (ores, chests, spawners, any mod block) |
| `get_nearby_entities` | Mobs and other entities nearby, sorted by distance |
| `get_block` | One block with its state and block entity data (chest contents, machine energy and progress); without coordinates the block you look at |
| `search_registry` | Finds exact item, block, entity, biome or enchantment ids, including modded ones |
| `get_recipes` | Recipes loaded in this world, to make an item or that use an item |
| `list_mods` | Installed mods and versions |
| `get_world_info` | Seed, difficulty, day, game rules, online players, dimensions, loader |
| `get_advancements` | Advancement progress of you or another player, with what is still missing |
| `get_quests` | The FTB Quests or Heracles book: chapters with done counts and the quests ready now, a whole chapter, one quest in full (description, tasks with progress, rewards, what it needs and unlocks), or a search. Progress is read live from FTB Quests, or from the last world save when it is not loaded. Heracles books are read without progress |
| `about_mod` | One mod explained (its own description, item, block, entity and fluid counts with names, guide book, quests about it, KubeJS lines that change it), or without a mod the whole pack at a glance |
| `read_guide` | Searches and reads the guide books that mods and the pack ship (Patchouli and Modonomicon entries, AE2 and other markdown guides) |
| `about_item` | Everything the pack's files say about one item or block (an id or its English name), each part labeled with its source: tooltips and descriptions, Ponder scenes, JEI info, guide entries, tags, recipes that make and use it, quests and KubeJS lines |
| `read_config` | A mod's config files as set in this pack (config, world/serverconfig, defaultconfigs): lists them, reads one with its comments, or shows only the settings matching a word |
| `study_mod` | A full study of one mod from its own files (description, what it says about each item, Ponder scenes, JEI info, guide contents, quests), cached per mod version in `claudecompanion/studies` |
| `craft_tree` | The crafting tree of an item down to raw materials, using the cheapest route (crafting, then furnaces, then machines), minus what is in your inventory and in chests and machines within 6 blocks, with the steps in order and the stations needed |
| `what_processes` | Every recipe type and machine that takes an item as input, grouped by machine, with what comes out |
| `where_to_find` | Where an item comes from in this world's data: the blocks that drop it, the features that place them with their heights and biomes per dimension, mob drops, chest and archaeology loot, loot modifiers and KubeJS loot lines |
| `next_step` | One next step toward a goal item or the quest you are on, with the reason chain behind it, so Claude guides one step at a time |
| `mod_page` | The official Modrinth page of an installed mod, matched by the SHA-1 of its jar: summary, links, the installed version's changelog and whether a newer version exists. Needs `allowWeb` |

Outside the game, with the default settings, Claude can also read files, edit its own memory folder and search the web. It cannot run shell commands or edit other files.

## Memory

Claude runs in your home folder by default, so it loads the same `CLAUDE.md` and auto memory as running `claude` in a terminal there. Things you tell it in game ("I prefer to learn the pack, do not give me items") get saved and are remembered next time, in any world. Change `workingDir` to give the game its own separate memory.

The companion bot runs in `<game folder>/claudecompanion/bot` by default, so it has its own memory and does not mix its play notes with yours. Change `botWorkingDir` to move it.

## Config

`config/claudecompanion.properties` is created on first start. Edits apply on the next message, no restart needed.

| Key | Default | Meaning |
|---|---|---|
| `claudeCommand` | empty (auto) | Path to the `claude` executable |
| `workingDir` | empty (home) | Folder Claude runs in, decides which memory and `CLAUDE.md` load |
| `model` | empty | Model alias or full name, empty uses your Claude Code default |
| `effort` | empty | `low`, `medium`, `high`, `xhigh` or `max` |
| `timeoutSeconds` | `600` | A request is cancelled after this long |
| `extraInstructions` | empty | Extra instructions added to every new conversation |
| `chatPrefixes` | `@claude,@c` | Chat words that send a message to Claude |
| `showToolCalls` | `true` | Gray line in chat for every action |
| `allowedPlayers` | empty | Extra player names or UUIDs allowed to use Claude |
| `allowWeb` | `true` | Allow WebSearch, WebFetch and `mod_page` |
| `fullPcAccess` | `false` | **Danger**, see below |
| `checkUpdates` | `true` | Look for a new version of the mod at most once a day |
| `botName` | `Claude` | Default companion name |
| `botModel` | `sonnet` | Companion model, also `/claude bot model` |
| `botEffort` | `low` | Companion reasoning effort, also `/claude bot effort` |
| `botWorkingDir` | empty | Folder the companion runs in, decides its memory |
| `botAllowWeb` | `true` | Companion may use WebSearch and WebFetch |
| `botTurnTimeoutSeconds` | `900` | One companion turn is cancelled after this long |
| `botExtraInstructions` | empty | Extra instructions for the companion, for example a personality |
| `botDefend` | `true` | Fight monsters that attack it or you, run from creepers and Wardens, back off to heal when nearly dead without a weapon |
| `botDigForPaths` | `true` | Dig through natural blocks on the way. Builds are never dug |
| `botMaxPathNodes` | `40000` | Path search limit per leg |
| `botSprint` | `true` | Sprint on long straight paths |
| `botUseBow` | `true` | Shoot creepers, skeletons, flying mobs and mobs it cannot reach when it has a bow and arrows |
| `botUseShield` | `true` | Put a carried shield in the off hand and raise it against arrows, between swings and when cornered by a creeper |
| `botAutoTorch` | `true` | Places torches it carries in dark caves and rooms, never while fighting |
| `botDeathMemory` | `5` | Recent deaths shown to the companion every turn (0 to 20, 0 turns it off) |
| `botSkin` | `claude` | Skin of new companions: `claude`, `none`, or a Minecraft player name. `/claude bot skin` changes the current one |
| `botTeleport` | `never` | `never` always walks. `dimension` teleports to you only when you are in another dimension. `far` also teleports while following when it is farther than `botTeleportDistance`, like a tamed wolf |
| `botTeleportDistance` | `48` | Distance for `botTeleport=far` |
| `botFollowDistance` | `3` | How close it stays when following |

## Security

**Who can use it.** The singleplayer world owner (also when the world is opened to LAN), the server console, and players listed in `allowedPlayers`. Everyone else gets "You are not allowed to talk to Claude in this world." On a dedicated server nobody can use it until you list them.

**What allowed players get.** Operator power over the world through Claude. Only list people you would give `/op`.

**The companion bot** plays in survival and has no command tool at all, so it cannot give items or change the world beyond what a normal player can do. Outside the game it can only edit its own memory folder and use the web. Only you and players in `allowedPlayers` can command it.

**`mod_page`.** It sends only the SHA-1 hash of the mod's jar to the public Modrinth API (no account, no player data), and only when `allowWeb` is on (`botAllowWeb` for the bot).

**Updates.** The check asks GitHub (or GitLab) for the latest release number and sends nothing about you. `checkUpdates=false` turns it off. Only people allowed to use Claude can run `/claude update`.

**The bridge.** The mod listens only on `127.0.0.1` on a random port, protected by a random token that changes every time the world starts. Nothing is exposed to your network.

**`fullPcAccess = true`.** Claude then runs with `bypassPermissions` and every tool, including Bash. That is a real shell on your computer driven from the Minecraft chat. Anyone you allowed in chat can then ask Claude to do anything your user account can do. Only turn it on when you play alone.

## How it works

```
Minecraft chat ──► mod ──► claude -p (your Claude Code, your memory)
                    ▲                │
                    └── MCP tools ◄──┘  (HTTP on 127.0.0.1, random token)
```

1. When a world or server starts, the mod opens a small MCP server on `127.0.0.1` with a random port and token.
2. Your message (plus a short line with your position, health and held item) goes to `claude -p --output-format stream-json`, with that MCP server attached and the permission rules above.
3. Claude's answers and actions are streamed back into your chat as they happen.
4. Tool calls run on the server thread, so they never touch the world from another thread.
5. The companion is a vanilla `ServerPlayer` on a connection with no client behind it. The mod moves it every tick with the same inputs a client would send (walk, jump, look, click), so physics, damage, hunger and advancements follow the normal rules. Its own `claude -p` conversation gets a bot only set of MCP tools.

## Troubleshooting

| Problem | Fix |
|---|---|
| `Could not find the claude executable` | Set `claudeCommand` to the output of `which claude` |
| `claude exited without an answer` | Run `claude -p "say hi"` in a terminal and fix the login or error it shows |
| Nothing happens for a long time | `/claude status` shows if it is still working, `/claude stop` cancels |
| `You are not allowed` on a server | Add your name to `allowedPlayers` |
| Claude answers in the wrong style | Tell it in game, it saves the preference to memory |
| The companion does not answer | With other people online, start with its name or `@bot`. `/claude bot status` shows if it is thinking |
| The companion keeps working when you want it to rest | `/claude bot stop` or `/claude goal pause` |

## Building

Every Minecraft version and loader is its own small Gradle project. They all compile the same shared code with Mojang mappings.

```
./build.sh
```

`build.sh` builds all five jars and defaults to the Java runtimes that Prism Launcher downloads. Override them with `JDK17=/path JDK21=/path JDK25=/path ./build.sh`. You need a JDK 17 (ForgeGradle 6), a JDK 21 (ForgeGradle 7 and ModDevGradle) and a JDK 25 (Fabric Loom 1.19 and the ForgeGradle 7 Mavenizer). The 1.20.1 jars target Java 17, the 1.21.1 jars target Java 21. Jars and `SHA256SUMS.txt` end up in `dist/`.

| Folder | What |
|---|---|
| `common/` | Code shared by every version and loader (chat, sessions, MCP bridge, prompt, config) |
| `common/.../bot/` | Companion bot: brain, actions, path finding, session, tools |
| `1.20.1/common/` | Game tools and bot glue (fake connection, crafting, food, advancements) for 1.20.1 |
| `1.20.1/forge/` | Forge entry point, also used by NeoForge 1.20.1, ForgeGradle 6 |
| `1.20.1/fabric/` | Fabric entry point, also used by Quilt, Fabric Loom 1.19 |
| `1.21.1/common/` | Game tools and bot glue for 1.21.1 (data components, holders, recipe holders) |
| `1.21.1/forge/` | Forge entry point, ForgeGradle 7 |
| `1.21.1/neoforge/` | NeoForge entry point, ModDevGradle 2 |
| `1.21.1/fabric/` | Fabric entry point, also used by Quilt, Fabric Loom 1.19 |

## Tested

Version 1.20.0 was tested on the same vanilla Forge 1.20.1 server. In a 30 minute `blaze_rods` run in the seed 12345 fortress it reached 6 of 7 rods without dying, killing 11 blazes and 6 wither skeletons (the run was cut short before the last rod). Earlier runs that day died to wither skeletons or blaze fire, so it is better but not yet sure. `barter` with 3 piglins traded 64 gold ingots in about 6 minutes (one piglin at a time took 6.5 minutes for 26) and kept its gold boots on when it got iron boots back. The other jars were built, not retested.

Version 1.19.0 was tested on a vanilla Forge 1.20.1 server (seed 12345) with scripted turns. `nether_portal` made 10 obsidian from a lava pool, built and lit the portal and `use_portal` went to the Nether and back. `explore` with `looking_for fortress` found a fortress 331 blocks away. `blaze_rods` built its shelter by the spawner and got up to 4 rods in one life (wither skeletons and fire still kill it at times). `find_stronghold` followed the eyes to the stronghold, found the portal room and opened the End portal. `fight_dragon` broke all crystals, including caged ones, and killed the Ender Dragon (advancement Free the End). A fall from y 175 was stopped by a water bucket at full health. The other jars were built, not retested.

Version 1.18.1 was tested on the same server. `alloy bronze` put 16 small native copper and 9 small cassiterite in a vessel (26 % tin), the pit kiln melted it into Bronze, it came out solid at 950°C, `cast` melted it again in the forge and poured Liquid Bronze into an ingot mold. `smith` with `weld` and `count` 7 welded 7 `gtceu:copper_double_ingot` in a row, set them on the ground hot and picked them up cool, then `craft` made `tfc:metal/anvil/copper` on a TFC workbench and `place_block` put it down. The other jars were built, not retested.

Version 1.18.0 was tested on the same TerraFirmaGreg Modern server. 16 small native copper pieces went into a ceramic vessel through its screen, a pit kiln melted them, `cast` filled ingot molds to 144 / 144 mB and topped up a partly filled one, and `cast` with `extract` gave `minecraft:copper_ingot`. `charcoal_pit` turned 16 logs into a burning pile and after 20000 ticks dug out 11 charcoal. `forge` built the 7 layer forge, put fuel in and lit it (1124°C). `smith` with `weld` heated two copper ingots to 868°C and welded `gtceu:copper_double_ingot` on a granite anvil, and on a copper anvil `smith` made `gtceu:copper_pickaxe_head` and `gtceu:copper_shovel_head` (7 steps). The other jars share this code and were built, not retested.

Version 1.17.0 was tested on the same TerraFirmaGreg Modern server. `screen open` on a lit firepit listed its 7 slots and its temperature value, and `put` added a log to the fuel slot. On a TFC oak workbench (FastWorkbench installed) two sticks put diagonally made a `tfc:firestarter` appear in the result slot, `take` moved it to the inventory and the sticks were used up. On a TFC barrel `button 0` sealed it (block state `sealed=true`). The other jars share this code and were built, not retested.

Version 1.16.0 was tested on a Forge 47.4.13 server with the full TerraFirmaGreg Modern 0.13.19 mod set and a TFC world. The companion picked up loose rocks, knapped a stone axe head and a stone knife head, crafted the axe and the knife, felled a whole oak (13 logs), built and lit a firepit in 4 tries, drank from a lake to full thirst in 6 sips, knapped an unfired jug and a large vessel from clay balls, cut 8 straw from bluegrass with the knife, and fired a jug in a pit kiln it dug by itself (after `time add ticks 9000` it took out a `tfc:ceramic/jug`). It cooked 3 raw pork on its firepit. The large vessel is a block in TFC and is not placed in the kiln yet. The other jars share this code and were built, not retested.

Version 1.4.0 was tested the same way. In a flooded stone tunnel with iron ore 24 blocks in, under a ceiling, the companion swam in, turned back in time twice (once digging up through the ceiling to breathe), never drowned, and `mine` then failed with the advice to block the water. A jungle tree and a fancy oak with branches were cut down whole from a single `mine` of 1 log (12 and 9 logs), with a dirt pillar for the top logs that was taken down again and no block left behind. It walked into a closed house through its door and back out, and the door was closed again both times. Shut in a dark stone box it placed a torch. `fill_holes` filled the 3 holes it had dug. With 4 health against two zombies it backed off, ate, came back and killed both, ending at 12 health. `fish` caught 2 cod from the shore of a pond with no wasted cast. On NeoForge 1.21.1 the tree came down whole and `fish` caught a salmon on the first cast.

Version 1.5.0 was tested on Forge 1.20.1. Walking past a crafting table and a furnace put both in its status within seconds, and after it took bread from a chest the chest showed up with what was left inside (12 iron ingots, 3 bread); when the chest was broken it was forgotten. The same failing `place_block` made twice and three times came back with the warning to change the plan. `build` with a `positions` list placed the supported spots and explained the floating one. A zombie standing next to the player was left alone, then killed within seconds of `/claude bot guard`, and `guard` with `on` false turned it off again.

Version 1.6.0 was tested on Forge 1.20.1 too. Two iron ore blocks on the surface showed up in its status with the nearest spot, and a diamond ore buried under the ground did not. With 6 raw beef and 1 bread the warning said to cook it at the furnace it had walked past, with its coordinates. A failed `craft` of an iron pickaxe pointed to the chest it had opened with 9 iron ingots, and a failed bow said string comes from spiders or cobwebs. Guarding, it killed a zombie holding an iron shovel and picked up the shovel and the rotten flesh by itself, without an extra turn, then went back to guarding.

Version 1.15.0 was tested on NeoForge 21.1.265 for 1.21.1 with a scripted client and on Forge 47.4.10 for 1.20.1. `/claude bot watch` sent the camera to the companion's entity and spectator mode; the watcher's position matched the companion's while it walked 20 blocks; sneaking or `watch off` put the player back in creative at the exact starting spot. After `/kill` the camera came back on the respawned companion within 2 seconds. Watching from the Nether moved the player to the companion in the Overworld and `watch off` returned them to the Nether. A relog while watching attached the camera again, a normal server stop restored the player before saving, and after a `kill -9` of the server the next join attached again and `watch off` restored mode, dimension and spot. The Fabric and Forge 1.21.1 builds share this code and were built, not retested.

Version 1.14.0 was tested on a Forge 47.4.10 dedicated server for Minecraft 1.20.1 with the All the Mods 9 Expert mods (Mekanism, Create, AE2, Thermal, FTB Quests and the pack's quest book). `where_to_find` gave osmium and diamond ore heights and biomes, the mobs that drop ender pearls, and certus quartz from its cluster blocks. `what_processes` grouped raw iron under 11 machines by their real names (Enrichment Chamber, Crusher, Pulverizer and others). `craft_tree` planned the Steel Casing through the Metallurgic Infuser with its carbon input read from the recipe file, and gave sensible trees for the ME Controller, Mechanical Press, Piston and Torch. `next_step` picked the next quest from the main questline and, for a goal, gave only the first step (raw iron for the Steel Casing) with its chain. `mod_page` found Create, Mekanism and Thermal by jar hash, and 239 of the pack's 348 jars are on Modrinth. With a live player on Forge 1.20.1, `craft_tree` counted the planks and ingots in the inventory and the cobblestone, raw iron and redstone in a nearby chest and furnace, and `get_block` without coordinates read the furnace being looked at (5 raw iron, 3 coal, its cook and burn time); with `allowWeb` off `mod_page` refused. On NeoForge 21.1.268 for 1.21.1, `where_to_find` (trial chamber loot included), `what_processes`, `craft_tree`, `next_step` and `get_block` worked. The Fabric and Forge 1.21.1 builds share this code and were built, not retested.

Version 1.13.0 was tested on a Forge 47.4.10 dedicated server for Minecraft 1.20.1 with Create 6.0.8, Mekanism 10.4.16, Occultism 1.158.0 with Modonomicon, AE2 with GuideME, FTB Quests and the All the Mods 9 Expert quest book and KubeJS scripts. `about_item` gave the Mechanical Press both of its Ponder scenes, its recipe, its Create quest; found the Metallurgic Infuser from its English name with Mekanism's own description and the three KubeJS lines that change it; gave vanilla items like the Furnace their names and recipes; and a vague name like "press" listed the modded matches first. `read_guide` read Occultism's Afrit Miner page from its Modonomicon book. `read_config` listed Mekanism's 8 config files and showed every osmium vein setting with its comments. `study_mod` on Create collected the tooltips of its items, 100+ Ponder scenes, the pack's own Create tips and its 58 quests in about 27 KB, and the second call came from the cache. Heracles 1.1.10 from its official maven loaded a hand written 3 quest book without errors, and `get_quests` showed its groups, tasks, rewards and dependencies. The other loaders share this code and were built, not retested.

Version 1.12.0 was tested on a Forge 47.4.10 dedicated server for Minecraft 1.20.1 with FTB Quests 2001.4.22, the All the Mods 9 Expert quest book (36 chapters, 1842 quests, text from the pack's KubeJS lang file) and a copy of a real team progress file. `get_quests` showed the same 17 done quests live from FTB Quests for the player in chat, for a named offline player, and for the companion's owner with FTB Quests removed, where it read the saved file instead. Ready, locked and done states matched the dependencies, untitled quests took their task names, tag and item filter tasks were spelled out and reward tables were named. `about_mod` described Croptopia and AE2 (found from the item id `ae2:controller`) with their item names, guide books and the KubeJS lines that change them, and the pack overview listed the biggest mods, the quest book, 218 KubeJS scripts and both guide books. `read_guide` read AE2's controller page and listed Croptopia's Patchouli entries. The other loaders share this code and were built, not retested.

Version 1.11.0 was tested on Forge 1.20.1. On flat ground with oak and birch trees and no wood in the bag, one `build_house` call for a 9x7 cabin cut 68 logs from the trees around, crafted 244 planks, 88 stairs and a door, and built the whole cabin. It has 12 upright log posts, 85 plank walls, 3 glass windows, 88 stairs that all face up the slope, a plank ridge, the door, the bed, the furnace, its own crafting table inside and 4 torches. Then it took away the 2 blocks it had pillared on. The first 7x7 try had mixed oak and birch, crafted only oak stairs and filled the top of the roof with planks, so it now crafts stairs from each kind of wood. In that try the wood cutting got stuck inside the unfinished house for 45 seconds, and the watchdog stopped it with the place it was stuck. The same call with the corner it gave finished the house and skipped what was done. Cutting a fancy oak left 15 dirt blocks in the canopy before and 2 after the change. `style simple` with cobblestone built the flat 5x5 box as before. The other jars share this code and were built, not retested.

Version 1.10.0 was tested on Forge 1.20.1. Sent 40 blocks straight down from a forest, the first build planned a way through a flooded cave under a river and ran out of air, so the search now knows water flows into what it digs and that a breath is short. After that it dug a straight staircase from where it stood, turned once, used a dry cave on the way and arrived in about two minutes. Six zombies on flat ground at full health made it pillar 2 up and kill them all from the top. One early round died when hits knocked it off the half built pillar, so it now steers back over the column, and after that it won 4 rounds out of 4 and took the pillar down every time. Against eight zombies starting at 10 health, twice, it healed to 20 on the pillar, killed all of them and left no block behind. Asked to attack a pig with only two chickens and a cow around, the answer named them, `explore` for a pig found the chicken 3 blocks away, and `attack food` killed both chickens, which it then ate raw at food 0. With the only crafting table on top of a 10 block obsidian column, `craft` gave up on it after about 10 seconds and crafted with its own. A Warden made it run along a path 28 blocks away, with no pillar. The other jars share this code and were built, not retested.

Version 1.9.0 was tested on Forge 1.20.1. With an empty inventory it ran across three floating platforms, jumping a 1 block gap and then a 2 block gap with a sprint, and arrived. Facing a spot with a stone brick pillar and a dirt hill, `build_house` moved the 7x7 house to open flat ground nearby, and with a bed, crafting table, furnace, chest and door in the bag it placed all of them inside, the bed head against the back wall. Given a corner on top of a 40 block dirt lump with a poppy, it dug out all 41 blocks first and then built the house. `farm` next to a water block tilled 14 plots and planted 12 (it ate two of the carrots on the way). With the crops grown it harvested 12, picked up the wheat, seeds and carrots, and planted 14. In a field with no water and only a water bucket it dug a hole, poured the water into it with nothing spilled, and tilled and planted 8 plots around it. The status named the next step, a stone pickaxe and sword with a wooden pickaxe and cobblestone, smelting with raw iron. Bridging a 4 block gap still works. The other jars share this code and were built, not retested.

Version 1.8.0 was tested on Forge 1.20.1. Between two floating stone islands 4 blocks apart, `go_to` bridged across with cobblestone and arrived. At the bottom of a 5 deep stone brick shaft it could not dig, it pillared up 4 blocks and walked out. With an iron sword at 11 health it killed three zombies and ended at 18. With no weapon at 8 health against four zombies in the open it backed off and got away. Cornered in a pen at 7 health by three zombies, it pillared up, took no more hits and came down later. A creeper spawned 5 blocks away was killed with the sword 3 times out of 3, with no explosion and full health each time. The other jars share this code and were built, not retested.

Version 1.7.0 was tested on Forge 1.20.1. With only 20 planks `build_house` refused and said a 7x7 house needs about 119 blocks. With enough planks, some glass, a door and torches it built the whole 7x7 house in under 45 seconds from one call (67 wall blocks, 3 glass windows, 49 roof blocks, the door, 4 torches inside) and remembered it as home. Then it walked out through its own door and `light_area` spread 19 torches over the dark ground around it.

Version 1.3.0 was tested on a Forge 47.4.28 dedicated server for Minecraft 1.20.1 and a NeoForge 21.1.267 one for 1.21.1, with `tests/fakeclaude.py` standing in for `claude -p` and `tests/mcclient.py`, which now prints the skin each player has and whether Mojang signed it. Both servers sent the Claude skin signed. On Forge, `/claude bot skin jeb_` copied that skin and `claude` brought ours back. The skin data was checked against Mojang's public key and its picture matches the SkinMC file pixel for pixel. Every bow shot hit two archer skeletons that were strafing 12 blocks away, 3 arrows each, and both were dead in about 6 seconds. A still creeper 18 blocks away took 3 arrows. Two creepers, one spawned 4 blocks from it, were shot dead while it backed off, and it took no damage. Against two archer skeletons with an iron sword, it ended three fights with 16, 20 and 20 health with a shield and 7, 4 and 4 without one. Deaths showed up in the next prompt with the cause, the place and the gear it had. On NeoForge 1.21.1 the bow, creeper and shield fights gave the same results, and it ended all three at full health. The Fabric jars share this code and were built, not retested.

Version 1.2.2 was tested the same way on Forge 1.20.1. With a stone sword every hit was a critical hit (3 hits per zombie instead of 4), and two zombies and a skeleton that started about 20 blocks away were dead in about 6 seconds while the companion lost 4.5 health. It picked the sword over a wooden axe and a pickaxe. Nearly dead with no weapon it ran 17 blocks, ate, then came back and won with its fists. It hunted three cows up to 40 blocks away and picked up all the leather and beef. `explore` found a villager on a hill 58 blocks away and listed the biomes, animals and exposed ores on the way. `build` made 3 high walls around a 5 by 5 area and then the roof, 73 blocks, all checked in the world. `craft` with only 3 logs and no table nearby made a table, placed it, and crafted a wooden pickaxe. 1.21.1 shares this code and was built, not retested in game.

Version 1.2.1 was tested on a Forge 47.4.28 dedicated server for Minecraft 1.20.1 with `tests/fakeclaude.py` standing in for `claude -p`, so every bot turn was a fixed list of tool calls. With a goal the companion walked 220 blocks over mountains with only `x` and `z` and stayed there. Without a goal it walked back. It stayed where it was told to stay, followed its owner 300 blocks across mountains and lakes, did not teleport when the owner went to the Nether, came back where it was after a server restart, and swam up from the bottom of deep water. `botTeleport=far` still teleports. The other loaders share this code and were built, not retested.

Version 1.2.0 was started on a real dedicated server for each loader below. A test client joined, spawned the companion, asked it in chat for logs and a crafting table, which it gathered and crafted, the guide answered `@claude` privately, and the companion died, respawned, left with its owner and came back.

| Minecraft | Loader |
|---|---|
| 1.21.1 | Fabric Loader 0.20.1 with Fabric API 0.116.18 (also a goal of three advancements done alone in two minutes, mid action chat replies, fights, rename, despawn and server restarts) |
| 1.21.1 | NeoForge 21.1.267 |
| 1.21.1 | Forge 52.1.20 |
| 1.20.1 | Forge 47.4.28 |
| 1.20.1 | NeoForge 47.1.106 (Forge jar) |
| 1.20.1 | Fabric Loader 0.20.1 with Fabric API 0.92.12 |

Quilt uses the Fabric jars and was not retested for 1.2.0. The night nap was not tested with a real client in bed.

Version 1.1.0 was started on a real dedicated server for each loader, and a test client joined, chatted and had Claude use its tools.

| Minecraft | Loader |
|---|---|
| 1.21.1 | Forge 52.1.21 |
| 1.21.1 | NeoForge 21.1.267 (every tool checked, including commands, effects, enchantments, chest contents and recipes) |
| 1.21.1 | Fabric Loader 0.20.1 with Fabric API 0.116.18 |
| 1.21.1 | Quilt Loader 0.30.2 with Fabric API 0.116.18 |
| 1.20.1 | Forge 47.4.29 |
| 1.20.1 | Fabric Loader 0.20.1 with Fabric API 0.92.12 |

Version 1.0.0 was started on a real dedicated server for each loader. On Forge 47.4.28, NeoForge 47.1.106 and Fabric Loader 0.20.1 (Fabric API 0.92.12), a test client joined, chatted and had Claude use its tools. On Quilt Loader 0.30.2 (QFAPI 7.7.0), Claude was tested through the server console. Earlier Forge only builds also ran on Forge 47.4.10 and in singleplayer in All the Mods 9 Expert.

## License

MIT. Not affiliated with Anthropic or Mojang.
