package io.github.giwasawa.bosslab.bosses.doom;

import com.google.gson.Gson;
import io.github.giwasawa.bosslab.core.BossSpec;
import net.runelite.api.ScriptID;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.VarPlayerID;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * The game ids in the Doom spec are the ones RuneLite itself uses.
 *
 * <p>The spec holds them as plain numbers, because nothing boss-specific is hard-coded
 * in Java. This is what stops those numbers being guesses: each is checked against the
 * constant RuneLite generates from the game cache, in the client this plugin is built
 * against. If Jagex renumbers something and RuneLite follows, this fails and names it.
 */
public class SpecIdsTest
{
	private BossSpec.Ids ids;

	@Before
	public void setUp() throws Exception
	{
		ids = BossSpec.load(new Gson(), "doom-of-mokhaiotl").ids;
	}

	@Test
	public void theEndOfDelveInterface()
	{
		assertEquals(InterfaceID.DOM_END_LEVEL_UI, (int) ids.widget("loot_chest_group"));
		assertEquals(InterfaceID.DomEndLevelUi.FRAME, (int) ids.widget("loot_chest_frame"));
		assertEquals(InterfaceID.DomEndLevelUi.LOOT_VALUE, (int) ids.widget("loot_chest_value"));
		assertEquals(InterfaceID.DomEndLevelUi.LOOT_CONTENTS, (int) ids.widget("loot_chest_contents"));
		assertEquals(InterfaceID.DomEndLevelUi.BTN_CLAIM, (int) ids.widget("btn_claim"));
		assertEquals(InterfaceID.DomEndLevelUi.BTN_DESCEND, (int) ids.widget("btn_descend"));
		// A component id carries its interface in the high bits.
		assertEquals((int) ids.widget("loot_chest_group"), ids.widget("loot_chest_frame") >> 16);
	}

	@Test
	public void theClaimScriptAndTheLootPile()
	{
		assertEquals(ScriptID.DOM_LOOT_CLAIM, (int) ids.script("loot_claim"));
		assertEquals(InventoryID.DOM_LOOTPILE, (int) ids.inventory("loot_pile"));
		assertEquals(InventoryID.DOM_LOOTPILE_DURING, (int) ids.inventory("loot_pile_during"));
	}

	@Test
	public void theBoss()
	{
		assertEquals(NpcID.DOM_BOSS, (int) ids.npcs.get("doom"));
		assertEquals(NpcID.DOM_BOSS_SHIELDED, (int) ids.npcs.get("doom_shielded"));
		assertEquals(NpcID.DOM_BOSS_BURROWED, (int) ids.npcs.get("doom_burrowed"));
	}

	@Test
	public void theVarpsCaptureModeWatches()
	{
		assertEquals(VarPlayerID.DOM_LAST_DELVE_LEVEL, (int) ids.varps.get("last_delve_level"));
		assertEquals(VarPlayerID.DOM_TOTAL_DURATION, (int) ids.varps.get("total_duration"));
		assertEquals(VarPlayerID.DOM_LAST_LEVEL_DURATION, (int) ids.varps.get("last_level_duration"));
		assertEquals(VarPlayerID.DOM_LEVEL_START_TIME, (int) ids.varps.get("level_start_time"));
		assertEquals(VarPlayerID.DOM_CURRENT_LEVEL_TEMP, (int) ids.varps.get("current_level_temp"));
	}
}
