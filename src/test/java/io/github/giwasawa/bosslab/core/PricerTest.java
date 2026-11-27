package io.github.giwasawa.bosslab.core;

import com.google.gson.Gson;
import io.github.giwasawa.bosslab.core.model.LoggedItem;
import net.runelite.api.ItemComposition;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The order of checks from section 4.1, which decides every gp figure in the project.
 */
public class PricerTest
{
	// Confliction gauntlets, tormented bracelet, demon tear, Mokhaiotl cloth.
	private static final int GAUNTLETS = 31106;
	private static final int BRACELET = 19544;
	private static final int TEAR = 31111;
	private static final int CLOTH = 31109;
	private static final int COAL = 453;
	private static final int BONES = 29378;       // sun-kissed bones, untradeable
	private static final int ORDINARY_KEY = 985;  // tradeable tooth half of key

	private ItemManager itemManager;
	private Pricer pricer;
	private BossSpec spec;

	@Before
	public void setUp() throws Exception
	{
		itemManager = Mockito.mock(ItemManager.class);
		pricer = new Pricer(itemManager);
		spec = BossSpec.load(new Gson(), "doom-of-mokhaiotl");
	}

	private void price(int itemId, long value)
	{
		Mockito.when(itemManager.getItemPrice(itemId)).thenReturn(value);
	}

	private void tradeable(int itemId, boolean canTrade, String name)
	{
		ItemComposition comp = Mockito.mock(ItemComposition.class);
		Mockito.when(comp.isTradeable()).thenReturn(canTrade);
		Mockito.when(comp.getName()).thenReturn(name);
		Mockito.when(comp.getNote()).thenReturn(-1);
		Mockito.when(itemManager.getItemComposition(itemId)).thenReturn(comp);
	}

	@Test
	public void aCraftedRuleBeatsEverythingElse()
	{
		// The cloth is untradeable, so ItemManager returns 0 for it. It must not be
		// valued at 0: its worth is the gauntlets it becomes, less the parts and tax.
		price(GAUNTLETS, 56_380_000);
		price(BRACELET, 15_000_000);
		price(TEAR, 281);
		price(CLOTH, 0);
		tradeable(CLOTH, false, "Mokhaiotl cloth");

		LoggedItem item = pricer.price(spec, CLOTH, 1, false);

		assertEquals(LoggedItem.PriceSource.CRAFTED, item.priceSource);
		// 56,380,000 - 15,000,000 - 2,810,000 - 1,127,600 tax = 37,442,400
		assertEquals(Integer.valueOf(37_442_400), item.priceEach);
	}

	@Test
	public void theGeTaxIsCapped()
	{
		// 2% of 400M would be 8M, but the cap is 5M.
		price(GAUNTLETS, 400_000_000);
		price(BRACELET, 0);
		price(TEAR, 0);
		BossSpec.CraftedValue rule = spec.crafted(CLOTH);
		// With no price for the parts the rule declines rather than guessing.
		assertNull(pricer.craftedValue(rule));

		price(BRACELET, 1);
		price(TEAR, 1);
		Integer v = pricer.craftedValue(rule);
		// 400,000,000 - 1 - 10,000 - 5,000,000 cap = 394,989,999
		assertEquals(Integer.valueOf(394_989_999), v);
	}

	@Test
	public void anUntradeableItemIsWorthNothing()
	{
		tradeable(BONES, false, "Sun-kissed bones");
		price(BONES, 160);   // a shop value, not a market price

		LoggedItem item = pricer.price(spec, BONES, 40, false);

		assertEquals(LoggedItem.PriceSource.UNTRADEABLE_ZERO, item.priceSource);
		assertEquals(Integer.valueOf(0), item.priceEach);
	}

	@Test
	public void anItemMatchedByNameIsAlsoWorthNothing()
	{
		// An elite clue's id varies per instance, so the spec matches it by name.
		int someClueId = 12073;
		tradeable(someClueId, true, "Clue scroll (elite)");
		price(someClueId, 0);

		LoggedItem item = pricer.price(spec, someClueId, 1, false);

		assertEquals(LoggedItem.PriceSource.UNTRADEABLE_ZERO, item.priceSource);
	}

	@Test
	public void aTradeableItemUsesTheCurrentPrice()
	{
		tradeable(COAL, true, "Coal");
		price(COAL, 147);

		LoggedItem item = pricer.price(spec, COAL, 30, true);

		assertEquals(LoggedItem.PriceSource.ITEM_MANAGER, item.priceSource);
		assertEquals(Integer.valueOf(147), item.priceEach);
		assertEquals(Boolean.TRUE, item.noted);
		assertEquals(30, item.qty);
	}

	@Test
	public void aTradeableItemWithNoPriceIsFlaggedRatherThanGuessed()
	{
		// The brief is explicit: record null, do not guess, and let the dashboard say
		// "price missing". Null is not zero.
		tradeable(COAL, true, "Coal");
		price(COAL, 0);

		LoggedItem item = pricer.price(spec, COAL, 5, false);

		assertEquals(LoggedItem.PriceSource.MISSING, item.priceSource);
		assertNull(item.priceEach);
	}

	@Test
	public void theOrdinaryToothHalfOfKeyIsStillWorthSomething()
	{
		// Only the moon key variant (30105) is untradeable. Treating 985 as untradeable
		// would quietly lose value on every run that drops one.
		tradeable(ORDINARY_KEY, true, "Tooth half of key");
		price(ORDINARY_KEY, 24_000);

		LoggedItem item = pricer.price(spec, ORDINARY_KEY, 1, false);

		assertEquals(LoggedItem.PriceSource.ITEM_MANAGER, item.priceSource);
		assertEquals(Integer.valueOf(24_000), item.priceEach);
	}
}
