package io.github.giwasawa.bosslab.core;

import com.google.gson.Gson;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The bundled spec resource is generated from spec.yaml. These tests guard the parts the
 * plugin depends on, so a bad regeneration fails here rather than in game.
 */
public class BossSpecTest
{
	private BossSpec spec;

	@Before
	public void setUp() throws Exception
	{
		spec = BossSpec.load(new Gson(), "doom-of-mokhaiotl");
	}

	@Test
	public void loadsTheGeneratedResource()
	{
		assertEquals("doom-of-mokhaiotl", spec.id);
		assertEquals("Doom of Mokhaiotl", spec.name);
		assertEquals(9, spec.rateCapAt);
		assertEquals("8+", spec.scoreboardCapLabel);
		assertEquals("delve", spec.boundaryUnit);
		assertEquals(4, spec.uniques.size());
	}

	@Test
	public void everyChatPatternCompiles()
	{
		assertFalse(spec.chatPatterns.isEmpty());
		for (BossSpec.ChatPattern p : spec.chatPatterns)
		{
			assertNotNull("pattern " + p.key + " must compile as a Java regex", p.compiled());
		}
	}

	@Test
	public void parsesADelveCompletionLine()
	{
		Pattern p = spec.pattern("delve_complete").compiled();
		Matcher m = p.matcher("Delve level: 7 duration: 2:23. Personal best: 2:23");
		assertTrue(m.find());
		assertEquals("7", m.group("delve"));
		assertEquals("2:23", m.group("duration"));
		assertEquals("2:23", m.group("pb"));
	}

	@Test
	public void parsesPreciseTimingWithMilliseconds()
	{
		// RuneLite's "Enable precise timing" setting adds fractional seconds.
		Matcher m = spec.pattern("delve_complete").compiled()
			.matcher("Delve level: 8 duration: 1:49.20. Personal best: 1:45.00");
		assertTrue(m.find());
		assertEquals("1:49.20", m.group("duration"));
		assertEquals("1:45.00", m.group("pb"));
	}

	@Test
	public void parsesADelveLineWithNoPersonalBest()
	{
		Matcher m = spec.pattern("delve_complete").compiled()
			.matcher("Delve level: 4 duration: 1:24.");
		assertTrue(m.find());
		assertEquals("4", m.group("delve"));
		assertNull(m.group("pb"));
	}

	@Test
	public void parsesADelveLineThatBeatThePersonalBest()
	{
		// A new best has its own wording: no full stop, and no "Personal best:" part.
		Matcher m = spec.pattern("delve_complete").compiled()
			.matcher("Delve level: 3 duration: 1:12 (new personal best)");
		assertTrue(m.find());
		assertEquals("3", m.group("delve"));
		assertEquals("1:12", m.group("duration"));
		assertEquals("new personal best", m.group("newpb"));
		assertNull(m.group("pb"));

		Matcher usual = spec.pattern("delve_complete").compiled()
			.matcher("Delve level: 3 duration: 1:20. Personal best: 1:12");
		assertTrue(usual.find());
		assertNull(usual.group("newpb"));
		assertEquals("1:12", usual.group("pb"));
	}

	@Test
	public void parsesTheWholeRunLine()
	{
		Matcher m = spec.pattern("run_complete").compiled()
			.matcher("Delve level 1 - 8 duration: 5:54. Personal best: 5:40");
		assertTrue(m.find());
		assertEquals("5:54", m.group("duration"));
	}

	@Test
	public void theWholeRunLineDoesNotMatchASingleDelveLine()
	{
		// "Delve level 1 - 8" and "Delve level: 1" must not be confused for each other,
		// or a run split would be recorded as a delve clear.
		assertFalse(spec.pattern("run_complete").compiled()
			.matcher("Delve level: 1 duration: 0:40. Personal best: 0:35").find());
		assertFalse(spec.pattern("delve_complete").compiled()
			.matcher("Delve level 1 - 8 duration: 5:54. Personal best: 5:40").find());
	}

	@Test
	public void parsesDeepDelvesCompleted()
	{
		Matcher m = spec.pattern("deep_delves").compiled().matcher("Deep delves completed: 12");
		assertTrue(m.find());
		assertEquals("12", m.group("count"));
	}

	@Test
	public void deepDelvesCarryTheScoreboardLabel()
	{
		// The scoreboard has separate rows for 8 and 8+, so delve 8 keeps its own label
		// and everything from 9 on is bucketed as 8+.
		assertEquals("7", spec.labelFor(7));
		assertEquals("8", spec.labelFor(8));
		assertEquals("8+", spec.labelFor(9));
		assertEquals("8+", spec.labelFor(27));
	}

	@Test
	public void knowsTheUntradeablesIncludingTheOnesTheBriefWasUnsureOf()
	{
		assertTrue("spirit seed", spec.expectedUntradeable(5317));
		assertTrue("sun-kissed bones", spec.expectedUntradeable(29378));
		assertTrue("moon key", spec.expectedUntradeable(30105));
		assertTrue("the cloth itself", spec.expectedUntradeable(31109));
		// The ordinary tooth half of key is a different, tradeable item. Valuing the
		// wrong one would quietly inflate every run.
		assertFalse("ordinary tooth half of key", spec.expectedUntradeable(985));
		assertTrue("elite clue, matched by name", spec.expectedUntradeableName("Clue scroll (elite)"));
	}

	@Test
	public void carriesTheClothCraftedValueRule()
	{
		BossSpec.CraftedValue rule = spec.crafted(31109);
		assertNotNull(rule);
		assertEquals(31106, rule.outputItemId);   // confliction gauntlets
		assertEquals(2, rule.subtract.size());    // bracelet and 10,000 tears
		assertEquals(0.02, rule.geTaxRate, 1e-9);
		assertEquals(5_000_000L, rule.geTaxCap);
	}

	@Test
	public void mapsAnItemIdBackToItsUniqueKey()
	{
		assertEquals("cloth", spec.uniqueKeyForItem(31109));
		assertEquals("treads", spec.uniqueKeyForItem(31088));
		assertNull(spec.uniqueKeyForItem(995));
	}

	@Test
	public void theLootChestWidgetsAreMappedFromRuneLitesOwnConstants()
	{
		// These came from InterfaceID$DomEndLevelUi in runelite-api, which is generated
		// from the game cache, so they did not need a capture session to find.
		// A component id packs its group in the high bits: 60227604 >> 16 == 919.
		assertEquals(Integer.valueOf(919), spec.ids.widget("loot_chest_group"));
		assertEquals(Integer.valueOf(60227604), spec.ids.widget("loot_chest_value"));
		assertEquals(Integer.valueOf(60227603), spec.ids.widget("loot_chest_contents"));
		assertEquals("the group must match the components it contains",
			919, spec.ids.widget("loot_chest_value") >> 16);
	}

	@Test
	public void whatIsStillUnknownIsNullRatherThanGuessed()
	{
		// Capture mode fills these in. A null means "not known yet", so the plugin falls
		// back to chat parsing instead of acting on a wrong id.
		assertNull("no delve varbit found in gameval", spec.ids.varbit("delve_level"));
		assertTrue("regions stay empty: the delves are instanced",
			spec.ids.regions.isEmpty());
	}
}
