package io.github.giwasawa.bosslab.core;

import com.google.gson.Gson;
import io.github.giwasawa.bosslab.core.model.LoggedItem;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Snapshots, diffs, dose counting and the rune pouch.
 *
 * <p>These are the places a supply cost can quietly go wrong, so they are pinned here
 * rather than discovered on the Windows PC.
 */
public class InventoryTrackerTest
{
	private static final int BREW4 = 6685;
	private static final int BREW3 = 6687;
	private static final int RESTORE4 = 3024;
	private static final int SHARK = 385;
	private static final int COAL = 453;
	private static final int COAL_NOTED = 454;
	private static final int DEATH_RUNE = 560;
	private static final int BLOOD_RUNE = 565;

	private Client client;
	private ItemManager itemManager;
	private InventoryTracker tracker;
	private BossSpec spec;

	private final Map<Integer, String> names = new HashMap<>();

	@Before
	public void setUp() throws Exception
	{
		client = Mockito.mock(Client.class);
		itemManager = Mockito.mock(ItemManager.class);
		tracker = new InventoryTracker(client, new Pricer(itemManager));
		spec = BossSpec.load(new Gson(), "doom-of-mokhaiotl");

		names.put(BREW4, "Saradomin brew(4)");
		names.put(BREW3, "Saradomin brew(3)");
		names.put(RESTORE4, "Super restore(4)");
		names.put(SHARK, "Shark");
		names.put(COAL, "Coal");
		names.put(COAL_NOTED, "Coal");
		names.put(DEATH_RUNE, "Death rune");
		names.put(BLOOD_RUNE, "Blood rune");

		for (Map.Entry<Integer, String> e : names.entrySet())
		{
			ItemComposition comp = Mockito.mock(ItemComposition.class);
			Mockito.when(comp.getName()).thenReturn(e.getValue());
			Mockito.when(comp.isTradeable()).thenReturn(true);
			// Only the noted coal reports a note, linking back to the loose id.
			Mockito.when(comp.getNote()).thenReturn(e.getKey() == COAL_NOTED ? 799 : -1);
			Mockito.when(comp.getLinkedNoteId()).thenReturn(e.getKey() == COAL_NOTED ? COAL : -1);
			Mockito.when(itemManager.getItemComposition(e.getKey())).thenReturn(comp);
		}
		Mockito.when(itemManager.getItemPrice(BREW4)).thenReturn(12_000L);
		Mockito.when(itemManager.getItemPrice(BREW3)).thenReturn(9_000L);
		Mockito.when(itemManager.getItemPrice(RESTORE4)).thenReturn(10_000L);
		Mockito.when(itemManager.getItemPrice(SHARK)).thenReturn(1_100L);
		Mockito.when(itemManager.getItemPrice(COAL)).thenReturn(147L);
		Mockito.when(itemManager.getItemPrice(DEATH_RUNE)).thenReturn(180L);
		Mockito.when(itemManager.getItemPrice(BLOOD_RUNE)).thenReturn(320L);
	}

	private void setInventory(int[]... idQtyPairs)
	{
		Item[] items = new Item[idQtyPairs.length];
		for (int i = 0; i < idQtyPairs.length; i++)
		{
			items[i] = new Item(idQtyPairs[i][0], idQtyPairs[i][1]);
		}
		ItemContainer c = Mockito.mock(ItemContainer.class);
		Mockito.when(c.getItems()).thenReturn(items);
		Mockito.when(client.getItemContainer(InventoryID.INV)).thenReturn(c);
	}

	private LoggedItem find(List<LoggedItem> items, int itemId)
	{
		for (LoggedItem i : items)
		{
			if (i.itemId == itemId)
			{
				return i;
			}
		}
		return null;
	}

	@Test
	public void aFourDoseBecomingAThreeDoseIsOneDose()
	{
		// The whole point of dose counting: this must read as one dose used, not as one
		// item lost and one item gained.
		setInventory(new int[]{BREW4, 1});
		InventoryTracker.Snapshot before = tracker.inventory();

		setInventory(new int[]{BREW3, 1});
		InventoryTracker.Snapshot after = tracker.inventory();

		List<LoggedItem> diff = tracker.diff(spec, before, after);
		assertEquals("one row, not two", 1, diff.size());
		assertEquals(-1, diff.get(0).qty);
	}

	@Test
	public void doseRowsArePricedPerDose()
	{
		setInventory(new int[]{BREW4, 1});
		List<LoggedItem> rows = tracker.toLogged(spec, tracker.inventory());

		LoggedItem brew = rows.get(0);
		assertEquals("four doses in the row", 4, brew.qty);
		// A full brew is 12,000, so a dose is 3,000. Four doses still total 12,000.
		assertEquals(Integer.valueOf(3_000), brew.priceEach);
		assertEquals(12_000, brew.qty * brew.priceEach);
	}

	@Test
	public void potionsOfDifferentDosesAddUpAsOneFamily()
	{
		setInventory(new int[]{BREW4, 2}, new int[]{BREW3, 1});
		List<LoggedItem> rows = tracker.toLogged(spec, tracker.inventory());

		assertEquals("brews are one row whatever the mix", 1, rows.size());
		assertEquals("2x4 + 1x3 doses", 11, rows.get(0).qty);
	}

	@Test
	public void differentPotionsStaySeparate()
	{
		setInventory(new int[]{BREW4, 1}, new int[]{RESTORE4, 1});
		assertEquals(2, tracker.toLogged(spec, tracker.inventory()).size());
	}

	@Test
	public void notedAndLooseStacksAreTheSameGoods()
	{
		setInventory(new int[]{COAL, 10}, new int[]{COAL_NOTED, 20});
		List<LoggedItem> rows = tracker.toLogged(spec, tracker.inventory());

		assertEquals("one coal row", 1, rows.size());
		assertEquals(30, rows.get(0).qty);
		assertEquals("priced as the loose item", Integer.valueOf(147), rows.get(0).priceEach);
	}

	@Test
	public void consumingFoodShowsAsANegativeQuantity()
	{
		setInventory(new int[]{SHARK, 12});
		InventoryTracker.Snapshot before = tracker.inventory();
		setInventory(new int[]{SHARK, 9});
		List<LoggedItem> diff = tracker.diff(spec, before, tracker.inventory());

		assertEquals(-3, find(diff, SHARK).qty);
	}

	@Test
	public void lootArrivingShowsAsAPositiveQuantity()
	{
		setInventory(new int[]{SHARK, 12});
		InventoryTracker.Snapshot before = tracker.inventory();
		setInventory(new int[]{SHARK, 12}, new int[]{COAL, 30});
		List<LoggedItem> diff = tracker.diff(spec, before, tracker.inventory());

		assertEquals(1, diff.size());
		assertEquals(30, find(diff, COAL).qty);
	}

	@Test
	public void anUnchangedInventoryProducesNoRows()
	{
		setInventory(new int[]{SHARK, 12}, new int[]{BREW4, 2});
		InventoryTracker.Snapshot before = tracker.inventory();
		InventoryTracker.Snapshot after = tracker.inventory();

		assertTrue("nothing changed, so nothing is logged",
			tracker.diff(spec, before, after).isEmpty());
	}

	@Test
	public void theRunePouchIsReadFromItsVarbits()
	{
		EnumComposition runes = Mockito.mock(EnumComposition.class);
		// The type varbit is an index into a game enum, not an item id.
		Mockito.when(runes.getIntValue(1)).thenReturn(DEATH_RUNE);
		Mockito.when(runes.getIntValue(2)).thenReturn(BLOOD_RUNE);
		Mockito.when(client.getEnum(Mockito.anyInt())).thenReturn(runes);

		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_TYPE_1)).thenReturn(1);
		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_QUANTITY_1)).thenReturn(400);
		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_TYPE_2)).thenReturn(2);
		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_QUANTITY_2)).thenReturn(250);

		List<LoggedItem> rows = tracker.toLogged(spec, tracker.runePouch());

		assertEquals(2, rows.size());
		assertEquals(400, find(rows, DEATH_RUNE).qty);
		assertEquals(250, find(rows, BLOOD_RUNE).qty);
	}

	@Test
	public void theDivinePouchExtraSlotsAreRead()
	{
		// Slots 4 to 6 exist for the divine pouch. Missing them would undercount runes.
		EnumComposition runes = Mockito.mock(EnumComposition.class);
		Mockito.when(runes.getIntValue(3)).thenReturn(DEATH_RUNE);
		Mockito.when(client.getEnum(Mockito.anyInt())).thenReturn(runes);
		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_TYPE_4)).thenReturn(3);
		Mockito.when(client.getVarbitValue(VarbitID.RUNE_POUCH_QUANTITY_4)).thenReturn(123);

		List<LoggedItem> rows = tracker.toLogged(spec, tracker.runePouch());

		assertEquals(1, rows.size());
		assertEquals(123, rows.get(0).qty);
	}

	@Test
	public void anEmptyOrMissingContainerIsHandled()
	{
		Mockito.when(client.getItemContainer(InventoryID.INV)).thenReturn(null);
		assertTrue(tracker.toLogged(spec, tracker.inventory()).isEmpty());
	}
}
