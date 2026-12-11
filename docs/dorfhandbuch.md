# Village Handbook

[← Project overview](../README.md) · [Installation](../README.md#installation) · [Release history archive](versionsarchiv.md)

Learn how residents work, how goods move around the village, and how the settlement grows. Start with the village board or watch a resident at work.

<a name="schnellstart"></a>

## Quick start

- **Check the village:** Look for the village board near the centre. The map shows important places; the Construction and Warehouses tabs show work in progress and missing supplies.
- **Inspect a villager:** Sneak and right-click with an empty hand to see their current work. Open the trading screen for the full dossier.
- **Plan a building of your own:** Operators can use `/villagerplus gebaeude anforderungen <type>` to see the requirements for a building type. See the [building inspection release notes](https://github.com/cvvluis/Villager-Repurposed/releases/tag/0.11.33-Playtest).

> [!NOTE]
> The detailed sections below also preserve historical settings and behaviour. Check the [release notes](https://github.com/cvvluis/Villager-Repurposed/releases) for the JAR you actually installed.

## Contents

- [Residents and daily life](#residents-and-daily-life)
- [Housing and village growth](#housing-and-village-growth)
- [Work, storage and trade](#work-storage-and-trade)
- [Commands and compatibility](#commands-and-compatibility)

<a name="bewohner-und-alltag"></a>

## Residents and daily life

What villagers do through the day, what affects their mood, and what they keep at home.

### Adult villager schedule

| Ticks after sunrise | Activity |
|---|---|
| 0–1,000 | **Morning:** breakfast from the personal chest, deliveries to village storage, and a chat in the square. |
| 1,000–2,800 | Primary job. |
| 2,800–3,300 | Break: meet neighbours and exchange gossip. |
| 3,300–5,000 | Primary job. |
| 5,000–6,500 | **Lunch** at the village square: make deliveries, eat together, restock, and talk. |
| 6,500–8,300 | Secondary job. |
| 8,300–8,800 | Break. |
| 8,800–10,500 | Secondary job. |
| 10,500–12,000 | **Evening:** dinner at home; deposit belongings in the personal chest. |
| 12,000 onward | Sleep at home using vanilla behaviour. |

Raids, panic and combat pause the schedule. Residents who have not eaten for a long time work at half speed.

### Names, homes and signs

- Villagers get a name from the mod’s name pool unless a player names them with a name tag.
- The bed a villager chooses through vanilla behaviour becomes their saved home.
- A sign by the door uses the door’s wood type and shows the resident’s name, profession and level. Shared houses identify their occupants.
- A mason can build a home when villagers lack beds or fewer than two spare beds are available. See the construction conditions below.

### Personal property

Residents can have a **personal chest** indoors near the bed, not outside the door. They store personal items there in the evening, keeping work goods and some provisions with them, and eat from it in the morning and evening. A villager earns **one emerald per 80 completed tasks** if village storage has an emerald to pay them. A player can open the chest, but opening it damages their reputation a little and destroying it does more damage. Neighbours can hear about either through gossip.

### Trading screen and wellbeing

The **Info** button above the trading screen opens the dossier to the left. It updates roughly once a second and shows the villager’s name, profession, level, activity, home, personal storage, wealth, reputation with you, gifts, tasks, conversations, and any price adjustment. The client needs the mod to show the button; the server supplies the data.

- **Hunger:** falls from the last meal to zero over 30,000 ticks. Below 25%, a villager snacks from their inventory if possible.
- **Energy:** falls from the last time the villager woke up to zero over 20,000 ticks. Sleep replenishes it.
- **Social:** falls over 15,000 ticks without conversation. Talking during breaks replenishes it.
- **Mood:** 30% hunger, 25% energy, 20% social, 15% housing, 10% health, plus up to 10 points for wealth.
- Mood below 50%, 35% and 20% reduces work time to three quarters, one half and one quarter respectively.
- Mood of at least 80% gives a 5% discount; below 25% gives a 10% surcharge. Below 10%, the villager may refuse to trade.
- Sneak-right-click with an empty hand to see a short summary in the chat overlay.

### Animations

Villagers can hold the relevant tools, food or materials, swing an arm, and play sounds and particles for breaking blocks, fishing, eating and talking. This does not add custom body poses, which would require new client models.

### Memory and gifts

- The mod slows vanilla reputation and gossip decay by a factor of four (`Config.GOSSIP_DECAY_DIVISOR`).
- Villagers remember their names, homes, doors, signs, chests, workplaces, completed tasks and gifts from each player.
- Sneak-right-click while holding an emerald, diamond, bread, golden carrot or cake to give a gift and improve reputation.
- Sneak-right-click with an empty hand to see a short summary of the resident and their current activity.

<a name="häuser-und-dorfentwicklung"></a>

## Housing and village growth

How the bell anchors the settlement, when villagers can build new homes, and what unlocks as the village grows.

### Village centre and world generation

The mod does not add a world-generation step. It recognises villages using the **bell** meeting point, including modded villages that use standard bells and beds. The older layout placed a 5×5 square, a **village double chest** and four lantern posts about three to nine blocks from the bell. An eligible existing double chest within 12 blocks could be reused.

### Building homes that fit the village

- **When:** Housing is a response to growth: a resident lacks a bed, or beds are full and the population exceeds the count at the last build.
- **How:** A mason can copy an existing recognised house block by block and turn the entrance toward the centre. Chests, signs and workstations with block entities are not copied as part of the shell. If no suitable enclosed house is found, the mason uses a template in the village’s style.
- **Materials:** Village storage supplies the required blocks. Nearby players can see a shortage message. `Config.MATERIAL_COST_PERCENT` controls how much is charged; zero is free.
- The project is saved at the bell across restarts. A completed home can get a path to the bell. Older well and field examples used eight wall blocks or a 7×7 plot with water and at least 16 seeds respectively.

### Growth milestones

| Residents and prerequisites | Example project |
|---|---|
| 3 or more | Well |
| 6 or more and at least one field | **Animal pen:** a 9×9 fence with a gate |
| 12 or more, all housed | **Town hall:** a 9×7 building with a tall gabled roof in the village’s style |
| 20 or more, town hall finished, homes within an appropriate 14–32 block radius | **Walls:** five blocks tall, with battlements, lanterns, nine-block corner towers, and four gates |
| Ongoing, based on prosperity | Lantern posts → market stall → monument → fountain → festival square |

Villagers build with materials from village storage, placing the blocks themselves.

### Fields

The reference progression uses up to six fields, roughly one per four residents. The first two are 7×7, the next two 9×9, and the final two 11×11. Larger fields use four water points.

### Village prosperity

Residents, buildings, fields and treasury items such as emeralds, diamonds, gold and iron contribute to prosperity. At 60 / 110 / 170 / 250 / 350 points, builders can plan the corresponding decorative project from the table. The status command and information panel show the score.

### Livestock

Villagers take feed from public storage: wheat for cows and sheep, carrots for pigs, seeds for chickens. In the reference behaviour, butchers manage surplus populations above eight per species and shepherds shear sheep.

<a name="arbeit-vorräte-und-handel"></a>

## Work, storage and trade

Who brings materials in, how supplies move, and what travellers bring with them.

### Professions

| Profession | Main task | Other work |
|---|---|---|
| Farmer | Harvests and replants crops | Bakes bread from three wheat and starts new fields when seeds are available |
| Shepherd | Shears sheep | Crafts beds from three wool and three planks |
| Butcher | Culls surplus animals and collects drops | Cooks meat, fish and potatoes |
| Fisherman | Fishes at water | Continues fishing |
| Armourer, weaponsmith or toolsmith | Repairs iron golems (+25 HP with an ingot, slower +5 without) | Smelts raw iron and nuggets into ingots |
| Cleric | Heals villagers, golems and players | Continues healing |
| Mason | Builds houses and wells and places torches | Continues building |
| Fletcher | Makes arrows and sticks | Continues crafting |
| Leatherworker | Makes books from leather and three paper | Continues crafting |
| Cartographer | Makes paper from three sugar cane | Continues crafting |
| Librarian | Makes bookshelves from six planks and three books | Continues crafting |
| Unemployed villager or nitwit | Carries items that have been lying around for more than five minutes to village storage | Continues hauling |

### Materials: mines, forestry and workshops

When a project needs materials, the village puts them on a **wish list**.

- **Mining:** A village can open a lantern-lit mine away from town, with stairs and a tunnel. Masons mine stone and smiths mine iron and coal. Water, lava, spawners or falling blocks can end a tunnel and cause another mine to be planned.
- **Forestry:** Fletchers fell trees from the top and replant if they have a sapling.
- **Workshops:** Masons and fletchers process logs into planks, base blocks into building shapes, and glass into panes. They can make stone bricks or smelt cobblestone and sand with fuel. Modded blocks can work if they follow vanilla naming conventions.

### Visitors

In the historical reference, villages of at least four residents see a visitor roughly every 1–1.5 days. Around 30% of visits are groups of two to four. Visitors bring profession-related goods and emeralds, trade for around half a day, and then leave. A visitor can settle when a bed is available; the reference chance is 35%. Until then, they do not work or count as residents.

### Trading caravans

The older wandering-trader example starts around five residents and a visit roughly every 1.5 days. Traders buy surplus items such as dirt, gravel, cobblestone above 288, ore, food or wool and sell goods from the wish list, seeds, saplings and torches. They can also provide the first livestock. Current linked-village routes and release-specific limits are described in the release notes.

<a name="befehle-und-kompatibilität"></a>

## Commands and compatibility

### Commands

These examples preserve the actual command names rather than translating them.

- `/villagerplus status` lists nearby residents and village status, including work, mood, homes, chest, projects, mine and wish list.
- `/villagerplus tafel [uebersicht|details|expeditionen]` opens the village board from a command.
- `/villagerplus gebaeude anforderungen <type>` lists building requirements for operators; use Tab for the supported type names.

### Other mods

- Subclasses of `Villager` and names assigned by other mods can be supported.
- Use the profession registry datapack tag `villagerplus:job/<farmer|shepherd|butcher|smith|cleric|mason|fisherman|fletcher|leatherworker|cartographer|librarian>`. Without a tag, the mod tries job-name keywords such as `farm` or `smith`, then falls back to hauling.
- The entity tag `villagerplus:ignored` excludes villager types.
- Other mods’ wood and wool can be sourced through vanilla block tags. Optional mixins use `@WrapOperation` with `require = 0`.
- The historical compatibility reference includes ChoiceTheorem’s Overhauled Village (CTOV) 4.1.0, Lithostitched and Cloth Config.

### World-generation mods

The copying system can identify a nearby house by its jigsaw structure piece and reuse its shape, roof and materials. The builder may level the surrounding terrain. Village loot chests are not adopted as communal storage.

### Build from source

Run `./gradlew build` with JDK 25 from the repository root (Windows: `.\gradlew.bat build`). The output is in `build/libs/` and depends on your checkout. The old 0.7.2 reference used the same Windows command, with settings in `Config.java`. To play, choose the JAR from [Releases → Assets](https://github.com/cvvluis/Villager-Repurposed/releases).

[↑ Back to the handbook](#village-handbook)
