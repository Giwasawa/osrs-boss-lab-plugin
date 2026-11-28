package io.github.giwasawa.bosslab.bosses.doom;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.giwasawa.bosslab.TestFiles;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.InventoryTracker;
import io.github.giwasawa.bosslab.core.JsonlWriter;
import io.github.giwasawa.bosslab.core.Pricer;
import io.github.giwasawa.bosslab.core.RunRecorder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.WorldView;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Whole runs, signal by signal, as the game would deliver them.
 *
 * <p>Each of these is a way a record used to come out wrong: a claim that was never
 * recognised as one, a first delve whose supplies went unmeasured because the run only
 * opened once it was over, a death booked against the delve before it, damage counted
 * against the wrong delve, a fee that arrived after the record had already been
 * written. The signals are also delivered twice and out of order, because the game
 * announces a clear in more than one way and nothing confirms which comes first.
 */
public class DoomRunFlowTest
{
	private static final int CHEST_GROUP = InterfaceID.DOM_END_LEVEL_UI;
	private static final int BOSS = NpcID.DOM_BOSS;
	private static final int CLAIM_SCRIPT = net.runelite.api.ScriptID.DOM_LOOT_CLAIM;

	private static final int SHARK = 385;
	private static final int COAL = 453;
	private static final int COAL_NOTED = 454;
	private static final int CLOTH = 31109;
	private static final int GAUNTLETS = 31106;
	private static final int BRACELET = 19544;
	private static final int TEARS = 31111;
	private static final int COINS = 995;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Client client;
	private RunRecorder recorder;
	private JsonlWriter writer;
	private DoomModule module;
	private Gson gson;
	private int tick;
	private boolean instanced = true;

	private final Map<Integer, Integer> inventory = new LinkedHashMap<>();
	private final Map<Integer, Integer> pile = new LinkedHashMap<>();
	private final Map<Integer, Integer> worn = new LinkedHashMap<>();
	private boolean pileExists = true;
	/** The container the game keeps the pile in while the run is still going. */
	private final Map<Integer, Integer> during = new LinkedHashMap<>();
	private boolean duringExists;
	private ItemManager itemManager;
	private String title;
	private String valueText;

	@Before
	public void setUp() throws Exception
	{
		gson = new Gson();
		client = Mockito.mock(Client.class);
		Mockito.when(client.getTickCount()).thenAnswer(i -> tick);

		WorldView view = Mockito.mock(WorldView.class);
		Mockito.when(view.isInstance()).thenAnswer(i -> instanced);
		Mockito.when(client.getTopLevelWorldView()).thenReturn(view);

		Mockito.when(client.getItemContainer(InventoryID.INV)).thenAnswer(i -> container(inventory));
		Mockito.when(client.getItemContainer(InventoryID.WORN)).thenAnswer(i -> container(worn));
		Mockito.when(client.getItemContainer(InventoryID.DOM_LOOTPILE))
			.thenAnswer(i -> pileExists ? container(pile) : null);
		Mockito.when(client.getItemContainer(InventoryID.DOM_LOOTPILE_DURING))
			.thenAnswer(i -> duringExists ? container(during) : null);

		Widget frame = Mockito.mock(Widget.class);
		Widget titleWidget = Mockito.mock(Widget.class);
		Mockito.when(titleWidget.getText()).thenAnswer(i -> title);
		Mockito.when(frame.getChild(1)).thenReturn(titleWidget);
		Mockito.when(client.getWidget(InterfaceID.DomEndLevelUi.FRAME)).thenReturn(frame);

		Widget value = Mockito.mock(Widget.class);
		Mockito.when(value.getText()).thenAnswer(i -> valueText);
		Mockito.when(client.getWidget(InterfaceID.DomEndLevelUi.LOOT_VALUE)).thenReturn(value);

		itemManager = Mockito.mock(ItemManager.class);
		item(itemManager, SHARK, "Shark", true, 800, -1, -1);
		item(itemManager, COAL, "Coal", true, 150, -1, COAL_NOTED);
		item(itemManager, COAL_NOTED, "Coal", true, 0, 799, COAL);
		item(itemManager, CLOTH, "Mokhaiotl cloth", false, 0, -1, -1);
		item(itemManager, GAUNTLETS, "Confliction gauntlets", true, 60_000_000, -1, -1);
		item(itemManager, BRACELET, "Tormented bracelet", true, 15_000_000, -1, -1);
		item(itemManager, TEARS, "Demon tear", true, 300, -1, -1);
		item(itemManager, COINS, "Coins", false, 1, -1, -1);

		InventoryTracker tracker = new InventoryTracker(client, new Pricer(itemManager));
		BossSpec spec = BossSpec.load(gson, "doom-of-mokhaiotl");
		writer = new JsonlWriter(TestFiles.rooted(folder.getRoot()), "doom-of-mokhaiotl", gson);

		ScheduledExecutorService executor = Mockito.mock(ScheduledExecutorService.class);
		Mockito.doAnswer(i -> {
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(executor).execute(Mockito.any(Runnable.class));

		recorder = new RunRecorder(client, tracker, spec, writer, executor, "test", f -> {
		});
		module = new DoomModule();
		inventory.put(SHARK, 10);
	}

	private static void item(ItemManager im, int id, String name, boolean tradeable,
							 int price, int note, int linked)
	{
		ItemComposition comp = Mockito.mock(ItemComposition.class);
		Mockito.when(comp.isTradeable()).thenReturn(tradeable);
		Mockito.when(comp.getNote()).thenReturn(note);
		Mockito.when(comp.getLinkedNoteId()).thenReturn(linked);
		Mockito.when(comp.getName()).thenReturn(name);
		Mockito.when(im.getItemComposition(id)).thenReturn(comp);
		Mockito.when(im.getItemPrice(id)).thenReturn((long) price);
	}

	private static ItemContainer container(Map<Integer, Integer> contents)
	{
		List<Item> items = new ArrayList<>();
		for (Map.Entry<Integer, Integer> e : contents.entrySet())
		{
			items.add(new Item(e.getKey(), e.getValue()));
		}
		ItemContainer c = Mockito.mock(ItemContainer.class);
		Mockito.when(c.getItems()).thenReturn(items.toArray(new Item[0]));
		return c;
	}

	// ---- the game's signals, delivered the way BossLabPlugin delivers them ----
	private void bossAppears()
	{
		if (!module.isInArea(null, null))
		{
			assertTrue(module.probeNpc(BOSS, recorder));
			module.onEnterArea(recorder);
		}
		module.onNpcSpawned(BOSS, recorder);
	}

	private void delveLine(int delve, String duration)
	{
		ChatMessage e = game("Delve level: " + delve + " duration: " + duration
			+ ". Personal best: 0:30");
		if (!module.isInArea(null, null))
		{
			assertTrue(module.probeChat(e));
			module.onEnterArea(recorder);
		}
		module.onChatMessage(e, recorder);
	}

	/** "Delve level: N", alone, as the player drops into a delve. Coloured, as in game. */
	private void startLine(int delve)
	{
		ChatMessage e = game("@mes_hl_red@Delve level: " + delve + "</col>");
		if (!module.isInArea(null, null))
		{
			assertTrue(module.probeChat(e));
			module.onEnterArea(recorder);
		}
		module.onChatMessage(e, recorder);
	}

	private static ChatMessage game(String message)
	{
		ChatMessage e = new ChatMessage();
		e.setType(ChatMessageType.GAMEMESSAGE);
		e.setMessage(message);
		return e;
	}

	/** The end-of-delve interface opens and, a tick later, has been built and is read. */
	private void chest(int level, String value)
	{
		title = "Level " + level + " Complete!";
		valueText = value;
		WidgetLoaded e = new WidgetLoaded();
		e.setGroupId(CHEST_GROUP);
		if (!module.isInArea(null, null))
		{
			assertTrue(module.probeWidget(CHEST_GROUP, recorder));
			module.onEnterArea(recorder);
		}
		module.onWidgetLoaded(e, recorder);
		tick();
	}

	/** The interface closes and nothing else: the player only looked. */
	private void closeChest()
	{
		module.onWidgetClosed(CHEST_GROUP, recorder);
	}

	/** The player descends: the interface closes, then the next delve's timer starts. */
	private void descend()
	{
		closeChest();
		levelStarts();
	}

	/** The game starts its timer for a delve, as its start-time value changing. */
	private void levelStarts()
	{
		VarbitChanged e = new VarbitChanged();
		e.setVarpId(VarPlayerID.DOM_LEVEL_START_TIME);
		e.setValue(350_000 + tick);
		module.onVarbitChanged(e, recorder);
	}

	private void claim()
	{
		module.onScript(CLAIM_SCRIPT, recorder);
		module.onWidgetClosed(CHEST_GROUP, recorder);
	}

	private void tick()
	{
		tick++;
		module.onTick(recorder);
	}

	private void ticks(int n)
	{
		for (int i = 0; i < n; i++)
		{
			tick();
		}
	}

	private List<String> written() throws IOException
	{
		return TestFiles.file(writer.currentFile()).exists()
			? TestFiles.lines(writer.currentFile()) : Collections.emptyList();
	}

	private JsonObject onlyRun() throws IOException
	{
		List<String> lines = written();
		assertEquals("expected exactly one record", 1, lines.size());
		return gson.fromJson(lines.get(0), JsonObject.class);
	}

	private static JsonObject boundary(JsonObject run, int i)
	{
		return run.getAsJsonArray("boundaries").get(i).getAsJsonObject();
	}

	private static int qty(JsonArray stacks, int itemId)
	{
		int total = 0;
		for (JsonElement el : stacks)
		{
			JsonObject s = el.getAsJsonObject();
			if (s.get("id").getAsInt() == itemId)
			{
				total += s.get("q").getAsInt();
			}
		}
		return total;
	}

	// ---- a whole run -------------------------------------------------
	@Test
	public void aClaimedRunIsRecordedAsAClaimDelveByDelve() throws Exception
	{
		bossAppears();
		assertTrue("the run opens when the fight does, not when it is over", recorder.runOpen());

		inventory.put(SHARK, 8);                    // two eaten in delve 1
		delveLine(1, "0:45");
		pile.put(COAL, 40);
		chest(1, "Value: 6,000 GP");
		descend();

		recorder.addDamageTaken(30);                // delve 2
		inventory.put(SHARK, 7);
		pile.put(COAL, 100);                        // the pile accumulates
		pile.put(CLOTH, 1);
		chest(2, "Value: 44,000,000 GP");           // no chat line this time
		claim();

		JsonObject run = onlyRun();
		assertEquals("claim", run.get("outcome").getAsString());
		assertEquals(2, run.get("depth_reached").getAsInt());
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertFalse("a claim forfeits nothing", run.has("chest_value_last"));
		assertEquals(10, qty(run.getAsJsonArray("inventory_start"), SHARK));

		JsonObject one = boundary(run, 0);
		assertEquals(1, one.get("index").getAsInt());
		assertEquals("cleared", one.get("result").getAsString());
		assertEquals("the game's own timing", 45.0, one.get("duration_s").getAsDouble(), 0.001);
		assertEquals("delve 1's own supplies", -2, qty(one.getAsJsonArray("inventory_diff"), SHARK));
		assertEquals(40, qty(one.getAsJsonArray("loot"), COAL));
		assertEquals(0, one.get("damage_taken").getAsInt());
		assertTrue("idle runs from the chest to the descent", one.has("idle_s"));
		assertEquals(6_000, one.get("chest_value_gp").getAsInt());

		JsonObject two = boundary(run, 1);
		assertEquals(2, two.get("index").getAsInt());
		assertEquals(-1, qty(two.getAsJsonArray("inventory_diff"), SHARK));
		assertEquals("only what this delve added to the pile", 60, qty(two.getAsJsonArray("loot"), COAL));
		assertEquals(1, qty(two.getAsJsonArray("loot"), CLOTH));
		assertEquals("damage lands on the delve it was taken in", 30, two.get("damage_taken").getAsInt());
		assertEquals("cloth", two.getAsJsonArray("uniques").get(0).getAsString());
		assertFalse("the last delve of a run has no idle time", two.has("idle_s"));
	}

	@Test
	public void theClothIsNeverValuedAtZero() throws Exception
	{
		bossAppears();
		delveLine(2, "1:00");
		pile.put(CLOTH, 1);
		chest(2, "Value: 1 GP");
		claim();

		JsonObject cloth = boundary(onlyRun(), 0).getAsJsonArray("loot").get(0).getAsJsonObject();
		// 60M gauntlets - 15M bracelet - 10,000 x 300 tears - 2% tax on the gauntlets.
		assertEquals(60_000_000 - 15_000_000 - 3_000_000 - 1_200_000, cloth.get("p").getAsInt());
		assertEquals("crafted", cloth.get("src").getAsString());
	}

	@Test
	public void notedLootIsLoggedAgainstTheItemThatHasAPrice() throws Exception
	{
		bossAppears();
		pile.put(COAL_NOTED, 25);
		pile.put(COINS, 5_000);
		chest(1, "Value: 8,750 GP");
		claim();

		JsonArray loot = boundary(onlyRun(), 0).getAsJsonArray("loot");
		JsonObject coal = loot.get(0).getAsJsonObject();
		assertEquals(COAL, coal.get("id").getAsInt());
		assertEquals(150, coal.get("p").getAsInt());
		assertTrue(coal.get("n").getAsBoolean());
		JsonObject coins = loot.get(1).getAsJsonObject();
		assertEquals("coins are worth their face value, not nothing", 1, coins.get("p").getAsInt());
	}

	// ---- death -------------------------------------------------------
	@Test
	public void aDeathIsBookedAgainstTheDelveBeingFought() throws Exception
	{
		bossAppears();
		pile.put(COAL, 40);
		chest(1, "Value: 300,000 GP");
		descend();
		recorder.addDamageTaken(99);
		module.onDeath(recorder);

		assertTrue("held open briefly, in case a fee line follows", written().isEmpty());
		ticks(60);

		JsonObject run = onlyRun();
		assertEquals("death", run.get("outcome").getAsString());
		assertEquals(2, run.get("depth_reached").getAsInt());
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertEquals("cleared", boundary(run, 0).get("result").getAsString());
		assertEquals(2, boundary(run, 1).get("index").getAsInt());
		assertEquals("died", boundary(run, 1).get("result").getAsString());
		assertEquals(99, boundary(run, 1).get("damage_taken").getAsInt());
		// A death opens no chest, so what was forfeited is whatever the last one said.
		assertEquals(300_000, run.get("chest_value_last").getAsInt());
	}

	@Test
	public void aDeathInTheFirstDelveIsStillARecord() throws Exception
	{
		bossAppears();
		inventory.put(SHARK, 4);
		module.onDeath(recorder);
		ticks(60);

		JsonObject run = onlyRun();
		assertEquals("death", run.get("outcome").getAsString());
		assertEquals(1, boundary(run, 0).get("index").getAsInt());
		assertEquals(-6, qty(boundary(run, 0).getAsJsonArray("inventory_diff"), SHARK));
	}

	@Test
	public void aFeeLineAfterTheDeathIsAttachedToIt() throws Exception
	{
		// The first is the real line when the fee comes out of the bank. The wording
		// for paying from the inventory or a death coffer has not been seen; for those
		// all that is assumed is a figure next to "reclaim" or "retrieve".
		for (String line : new String[]{
			"Payment has been taken from your bank: 75,000 x Coins",
			"You pay 75,000 coins to reclaim your items.",
			"It costs 75,000 gp to retrieve your items.",
			"Reclaim fee: 75,000 coins"})
		{
			setUp();
			TestFiles.file(writer.currentFile()).delete();
			bossAppears();
			chest(1, "Value: 300,000 GP");
			descend();
			module.onDeath(recorder);
			tick();
			module.onChatMessage(game("Oh dear, you are dead!"), recorder);
			assertTrue("still waiting for the fee", written().isEmpty());
			module.onChatMessage(game(line), recorder);

			JsonObject run = onlyRun();
			assertEquals("death", run.get("outcome").getAsString());
			assertEquals(line, 75_000, run.get("death_fee").getAsInt());
		}
	}

	@Test
	public void loggingOutStraightAfterDyingDoesNotRelabelTheDeath() throws Exception
	{
		bossAppears();
		chest(1, "Value: 1 GP");
		descend();
		module.onDeath(recorder);
		recorder.endRun("logout");              // what the plugin does on the login screen

		assertEquals("death", onlyRun().get("outcome").getAsString());
	}

	@Test
	public void aNewAttemptAfterADeathIsASeparateRun() throws Exception
	{
		bossAppears();
		module.onDeath(recorder);
		tick();
		module.onNpcSpawned(NpcID.DOM_BOSS_BURROWED, recorder);   // the boss, as the player falls
		assertTrue("that is not a new attempt", written().isEmpty());
		startLine(1);                           // straight back in
		bossAppears();
		chest(1, "Value: 1 GP");
		claim();

		List<String> lines = written();
		assertEquals(2, lines.size());
		assertEquals("death", gson.fromJson(lines.get(0), JsonObject.class).get("outcome").getAsString());
		assertEquals("claim", gson.fromJson(lines.get(1), JsonObject.class).get("outcome").getAsString());
	}

	// ---- signals twice, late, or missing -----------------------------
	@Test
	public void aClearAnnouncedTwiceIsOneDelve() throws Exception
	{
		bossAppears();
		delveLine(1, "0:45");
		chest(1, "Value: 1 GP");
		delveLine(1, "0:45");                   // and again, late
		claim();

		JsonObject run = onlyRun();
		assertEquals(1, run.getAsJsonArray("boundaries").size());
		assertEquals(45.0, boundary(run, 0).get("duration_s").getAsDouble(), 0.001);
	}

	@Test
	public void theChatLineArrivingAfterTheChestStillSetsTheTiming() throws Exception
	{
		bossAppears();
		chest(1, "Value: 1 GP");
		delveLine(1, "0:52");
		claim();

		JsonObject run = onlyRun();
		assertEquals(1, run.getAsJsonArray("boundaries").size());
		assertEquals(52.0, boundary(run, 0).get("duration_s").getAsDouble(), 0.001);
	}

	@Test
	public void theBossReappearingBeforeTheChestIsNotANewDelve() throws Exception
	{
		bossAppears();
		delveLine(1, "0:45");
		module.onNpcSpawned(NpcID.DOM_BOSS_BURROWED, recorder);   // a form change after the kill
		recorder.addDamageTaken(5);
		pile.put(COAL, 40);
		chest(1, "Value: 6,000 GP");
		assertFalse("the delve begun too soon is taken back", recorder.boundaryOpen());
		descend();
		assertEquals(2, recorder.currentBoundary());
		chest(2, "Value: 6,000 GP");
		claim();

		JsonObject run = onlyRun();
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertEquals(5, boundary(run, 0).get("damage_taken").getAsInt());
		assertEquals(40, qty(boundary(run, 0).getAsJsonArray("loot"), COAL));
		assertEquals(0, boundary(run, 1).getAsJsonArray("loot").size());
	}

	@Test
	public void theBossChangingFormMidFightIsNotANewDelve() throws Exception
	{
		bossAppears();
		module.onNpcSpawned(NpcID.DOM_BOSS_SHIELDED, recorder);
		module.onNpcSpawned(NpcID.DOM_BOSS, recorder);
		chest(1, "Value: 1 GP");
		claim();

		assertEquals(1, onlyRun().getAsJsonArray("boundaries").size());
	}

	@Test
	public void reopeningTheSameChestRecordsNothingTwice() throws Exception
	{
		bossAppears();
		pile.put(COAL, 40);
		chest(1, "Value: 6,000 GP");
		descend();                              // closed without choosing
		chest(1, "Value: 6,000 GP");            // looked again
		claim();

		JsonObject run = onlyRun();
		assertEquals(1, run.getAsJsonArray("boundaries").size());
		assertEquals(40, qty(boundary(run, 0).getAsJsonArray("loot"), COAL));
	}

	@Test
	public void joiningPartWayRecordsTheRealDelveNumber() throws Exception
	{
		// The plugin was switched on mid-run: the first thing it sees is a chest.
		pile.put(COAL, 500);
		chest(5, "Value: 75,000 GP");
		claim();

		JsonObject run = onlyRun();
		assertEquals("claim", run.get("outcome").getAsString());
		assertEquals(5, boundary(run, 0).get("index").getAsInt());
		assertEquals(5, run.get("depth_reached").getAsInt());
	}

	@Test
	public void anUnreadableTitleFallsBackToTheDelveBeingFought() throws Exception
	{
		bossAppears();
		chest(1, "Value: 1 GP");
		descend();
		title = null;
		WidgetLoaded e = new WidgetLoaded();
		e.setGroupId(CHEST_GROUP);
		module.onWidgetLoaded(e, recorder);
		tick();
		claim();

		JsonObject run = onlyRun();
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertEquals(2, boundary(run, 1).get("index").getAsInt());
	}

	@Test
	public void aMissingLootPileIsHarmless() throws Exception
	{
		pileExists = false;
		bossAppears();
		chest(1, "Value: unknown");
		claim();

		JsonObject run = onlyRun();
		assertEquals(0, boundary(run, 0).getAsJsonArray("loot").size());
		assertFalse("unreadable text records nothing rather than something wrong",
			boundary(run, 0).has("chest_value_gp"));
	}

	@Test
	public void aShortReadingOfThePileCountsNothingTwice() throws Exception
	{
		bossAppears();
		pile.put(COAL, 40);
		chest(1, "Value: 1 GP");
		descend();
		pile.put(COAL, 15);                     // read while the interface was closing
		chest(2, "Value: 1 GP");
		descend();
		pile.put(COAL, 60);
		chest(3, "Value: 1 GP");
		claim();

		JsonObject run = onlyRun();
		assertEquals(40, qty(boundary(run, 0).getAsJsonArray("loot"), COAL));
		assertEquals(0, qty(boundary(run, 1).getAsJsonArray("loot"), COAL));
		assertEquals("only what was added, not the whole pile again",
			20, qty(boundary(run, 2).getAsJsonArray("loot"), COAL));
	}

	@Test
	public void closingTheChestWithoutDescendingBeginsNothing() throws Exception
	{
		bossAppears();
		chest(1, "Value: 1 GP");
		closeChest();
		assertFalse(recorder.boundaryOpen());
		recorder.endRun("logout");

		assertEquals(1, onlyRun().getAsJsonArray("boundaries").size());
	}

	// ---- leaving -----------------------------------------------------
	@Test
	public void leavingTheInstanceWithoutClaimingEndsTheRunAsUnknown() throws Exception
	{
		bossAppears();
		pile.put(COAL, 40);
		chest(1, "Value: 6,000 GP");
		descend();

		instanced = false;                      // teleported out
		ticks(20);

		JsonObject run = onlyRun();
		assertEquals("unknown", run.get("outcome").getAsString());
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertEquals("the delve never finished is recorded as left, not dropped",
			"left", boundary(run, 1).get("result").getAsString());
		assertEquals(2, boundary(run, 1).get("index").getAsInt());
		assertEquals(6_000, run.get("chest_value_last").getAsInt());
		assertFalse("and the module has let go of the area", module.isInArea(null, null));
	}

	@Test
	public void afterAClaimTheModuleLetsGoOnceThePlayerIsOutside() throws Exception
	{
		bossAppears();
		chest(1, "Value: 1 GP");
		claim();
		instanced = false;
		ticks(20);

		assertFalse(module.isInArea(null, null));
		assertEquals(1, written().size());
	}

	@Test
	public void anArenaThatIsNotInstancedIsNotTreatedAsLeft() throws Exception
	{
		// The delves being instanced is learned from where the boss shows up, never
		// assumed. Were they not, standing outside an instance must mean nothing.
		instanced = false;
		bossAppears();
		ticks(40);

		assertTrue(recorder.runOpen());
		assertTrue(written().isEmpty());
	}

	@Test
	public void loggingOutMidFightRecordsTheDelveAsLeft() throws Exception
	{
		bossAppears();
		inventory.put(SHARK, 7);
		recorder.endRun("logout");

		JsonObject run = onlyRun();
		assertEquals("logout", run.get("outcome").getAsString());
		assertEquals("left", boundary(run, 0).get("result").getAsString());
		assertEquals("what it cost is still known",
			-3, qty(boundary(run, 0).getAsJsonArray("inventory_diff"), SHARK));
	}

	@Test
	public void aRunWithNothingInItWritesNothing() throws Exception
	{
		startLine(1);                           // dropped in, and no fight ever began
		recorder.endRun("logout");
		assertTrue(written().isEmpty());
	}

	// ---- the second real session: a quick descent, and a weapon swap ---
	/** The game delivers the pile, as it does when the interface opens. */
	private void pileDelivered(Map<Integer, Integer> contents)
	{
		module.onItemContainer(InventoryID.DOM_LOOTPILE_DURING,
			container(contents).getItems(), recorder);
	}

	@Test
	public void descendingAtOnceStillPutsTheLootOnItsOwnDelve() throws Exception
	{
		// The pile is there on the tick the interface opens and gone by the next, when
		// the player has already descended. Nothing can be read from it a tick later.
		pileExists = false;
		Map<Integer, Integer> delivered = new LinkedHashMap<>();
		startLine(1);
		bossAppears();
		for (int delve = 1; delve <= 3; delve++)
		{
			delveLine(delve, "0:45");
			delivered.put(COAL, 40 * delve);
			pileDelivered(delivered);
			openChest(delve, "Value: 1 GP");
			closeChest();
			startLine(delve + 1);
			tick();
			levelStarts();
		}
		recorder.endRun("logout");

		JsonObject run = onlyRun();
		for (int i = 0; i < 3; i++)
		{
			assertEquals("delve " + (i + 1), 40, qty(boundary(run, i).getAsJsonArray("loot"), COAL));
		}
	}

	@Test
	public void aNewPersonalBestStillEndsTheDelveAndIsFlagged() throws Exception
	{
		startLine(1);
		bossAppears();
		module.onChatMessage(game("Delve level: 1 duration: @mes_hl_red@0:41</col> (new personal best)"),
			recorder);
		recorder.endRun("logout");

		JsonObject run = onlyRun();
		assertEquals("cleared", boundary(run, 0).get("result").getAsString());
		assertEquals(41.0, boundary(run, 0).get("duration_s").getAsDouble(), 0.01);
		JsonObject line = run.getAsJsonArray("pb_lines").get(0).getAsJsonObject();
		assertTrue(line.get("is_new_pb").getAsBoolean());
		assertFalse(line.has("pb_s") && !line.get("pb_s").isJsonNull());
	}

	@Test
	public void aChestNeverOpenedIsMarkedAndItsLootLandsOnTheNextOneOpened() throws Exception
	{
		// The third real session: jumping down without opening the chest. The game
		// sends no pile then, so delve 2's loot can only show up in delve 3's chest.
		pileExists = false;
		Map<Integer, Integer> delivered = new LinkedHashMap<>();
		startLine(1);
		bossAppears();

		delveLine(1, "0:45");
		delivered.put(COAL, 40);
		pileDelivered(delivered);
		openChest(1, "Value: 1 GP");
		closeChest();
		startLine(2);
		tick();
		levelStarts();

		delveLine(2, "0:50");                   // cleared, chest left shut
		startLine(3);
		tick();
		levelStarts();

		delveLine(3, "0:55");
		delivered.put(COAL, 120);
		pileDelivered(delivered);
		openChest(3, "Value: 3 GP");
		recorder.endRun("logout");

		JsonObject run = onlyRun();
		assertFalse(boundary(run, 0).has("chest_not_read"));
		assertTrue(boundary(run, 1).get("chest_not_read").getAsBoolean());
		assertEquals(0, boundary(run, 1).getAsJsonArray("loot").size());
		assertFalse(boundary(run, 2).has("chest_not_read"));
		assertEquals("both delves' loot", 80, qty(boundary(run, 2).getAsJsonArray("loot"), COAL));
	}

	@Test
	public void aPileDeliveredBeforeTheClearIsAnnouncedWaitsForIt() throws Exception
	{
		pileExists = false;
		bossAppears();
		delveLine(1, "0:45");
		Map<Integer, Integer> delivered = new LinkedHashMap<>();
		delivered.put(COAL, 40);
		pileDelivered(delivered);
		descend();

		delivered.put(COAL, 100);
		pileDelivered(delivered);               // delve 2's loot, a moment before its line
		delveLine(2, "0:50");
		recorder.endRun("logout");

		JsonObject run = onlyRun();
		assertEquals(40, qty(boundary(run, 0).getAsJsonArray("loot"), COAL));
		assertEquals("not booked against the delve before", 60, qty(boundary(run, 1).getAsJsonArray("loot"), COAL));
	}

	@Test
	public void swappingAWeaponIsNotASupplyUsed() throws Exception
	{
		inventory.put(GAUNTLETS, 1);            // carried
		worn.put(BRACELET, 1);                  // worn
		bossAppears();
		inventory.remove(GAUNTLETS);            // swapped over mid-fight
		inventory.put(BRACELET, 1);
		worn.remove(BRACELET);
		worn.put(GAUNTLETS, 1);
		inventory.put(SHARK, 9);
		delveLine(1, "0:45");
		recorder.endRun("logout");

		JsonObject one = boundary(onlyRun(), 0);
		assertEquals(0, qty(one.getAsJsonArray("inventory_diff"), GAUNTLETS));
		assertEquals(0, qty(one.getAsJsonArray("inventory_diff"), BRACELET));
		assertEquals(0, one.getAsJsonArray("equipment_diff").size());
		assertEquals("what was really used is still there", -1, qty(one.getAsJsonArray("inventory_diff"), SHARK));
	}

	// ---- the first real session, 2026-11-27, signal for signal -------
	private void at(int t)
	{
		while (tick < t)
		{
			tick();
		}
	}

	private void realDelveLine(int delve, String duration, String pb)
	{
		module.onChatMessage(game("Delve level: " + delve + " duration: @mes_hl_red@" + duration
			+ "</col>. Personal best: @mes_hl_red@" + pb + "</col>"), recorder);
		module.onChatMessage(game("Total duration: @mes_hl_red@" + duration + "</col>"), recorder);
	}

	private void openChest(int level, String value)
	{
		title = "Level " + level + " Complete!";
		valueText = value;
		WidgetLoaded e = new WidgetLoaded();
		e.setGroupId(CHEST_GROUP);
		module.onWidgetLoaded(e, recorder);
	}

	@Test
	public void theRealClaimAtDelveFourReplaysAsOneCleanRun() throws Exception
	{
		final int adamantite = 451, runeChain = 1149, cannonball = 2, bolts = 9342, filler = 6512;
		for (int id : new int[]{adamantite, runeChain, cannonball, bolts, filler})
		{
			item(itemManager, id, "item " + id, true, 100, -1, -1);
		}
		recorder.setCaptureMode(true);
		pileExists = false;                     // the claimed pile does not exist yet
		duringExists = true;

		tick = 1193;
		startLine(1);
		at(1198);
		bossAppears();
		levelStarts();
		at(1269);
		realDelveLine(1, "0:43", "0:35");
		at(1280);
		during.put(adamantite, 3);
		openChest(1, "Value: 30,996 GP");
		at(1283);
		closeChest();
		at(1286);
		startLine(2);
		at(1291);
		levelStarts();

		at(1381);
		realDelveLine(2, "0:54", "0:43");
		at(1388);
		during.put(runeChain, 1);
		openChest(2, "Value: 89,650 GP");
		at(1390);
		closeChest();
		at(1393);
		startLine(3);
		at(1398);
		levelStarts();

		at(1565);
		realDelveLine(3, "1:40", "1:14");
		at(1578);
		during.put(cannonball, 315);
		during.put(TEARS, 50);
		openChest(3, "Value: 173,945 GP");
		at(1580);
		closeChest();                           // looked, closed, drank a dose...
		at(1585);
		duringExists = false;                   // ...and looked again as it was closing
		openChest(3, "Value: 173,945 GP");
		closeChest();
		duringExists = true;
		at(1589);
		startLine(4);
		at(1594);
		levelStarts();

		at(1786);
		realDelveLine(4, "1:55", "1:15");
		at(1795);
		during.put(TEARS, 110);
		during.put(bolts, 14);
		openChest(4, "Value: 309,427 GP");
		at(1799);
		module.onScript(CLAIM_SCRIPT, recorder);
		pileExists = true;                      // claimed: the pile moves containers
		pile.putAll(during);
		openChest(4, "Value: 309,427 GP");      // the interface loads once more
		at(1803);
		closeChest();
		instanced = false;                      // and the player teleports away
		module.onNpcSpawned(8029, recorder);
		at(1830);

		JsonObject run = onlyRun();             // no second, phantom record
		assertEquals("claim", run.get("outcome").getAsString());
		assertEquals(4, run.get("depth_reached").getAsInt());
		JsonArray delves = run.getAsJsonArray("boundaries");
		assertEquals(4, delves.size());

		double[] seconds = {43, 54, 100, 115};
		int[] starts = {1198, 1291, 1398, 1594};
		int[] ends = {1269, 1381, 1565, 1786};
		int[] chest = {30_996, 89_650, 173_945, 309_427};
		for (int i = 0; i < 4; i++)
		{
			JsonObject b = boundary(run, i);
			assertEquals(i + 1, b.get("index").getAsInt());
			assertEquals("cleared", b.get("result").getAsString());
			assertEquals("the game's own time", seconds[i], b.get("duration_s").getAsDouble(), 0.001);
			assertEquals("starts when the game's timer does", starts[i], b.get("start_tick").getAsInt());
			assertEquals("ends on the kill, not at the chest", ends[i], b.get("end_tick").getAsInt());
			assertEquals(chest[i], b.get("chest_value_gp").getAsInt());
			assertEquals("idle on every delve but the last", i < 3, b.has("idle_s"));
		}

		assertEquals(3, qty(boundary(run, 0).getAsJsonArray("loot"), adamantite));
		assertEquals(1, boundary(run, 0).getAsJsonArray("loot").size());
		assertEquals(1, qty(boundary(run, 1).getAsJsonArray("loot"), runeChain));
		assertEquals(1, boundary(run, 1).getAsJsonArray("loot").size());
		assertEquals(315, qty(boundary(run, 2).getAsJsonArray("loot"), cannonball));
		assertEquals(50, qty(boundary(run, 2).getAsJsonArray("loot"), TEARS));
		assertEquals(2, boundary(run, 2).getAsJsonArray("loot").size());
		assertEquals("only what delve 4 added", 60, qty(boundary(run, 3).getAsJsonArray("loot"), TEARS));
		assertEquals(14, qty(boundary(run, 3).getAsJsonArray("loot"), bolts));
		assertEquals(2, boundary(run, 3).getAsJsonArray("loot").size());

		JsonArray pbs = run.getAsJsonArray("pb_lines");
		assertEquals(4, pbs.size());
		assertEquals(43.0, pbs.get(0).getAsJsonObject().get("duration_s").getAsDouble(), 0.001);
		assertEquals(35.0, pbs.get(0).getAsJsonObject().get("pb_s").getAsDouble(), 0.001);

		for (JsonElement el : run.getAsJsonArray("unknown_events"))
		{
			JsonObject e = el.getAsJsonObject();
			assertFalse("nothing from outside the delves: " + e,
				"npc".equals(e.get("kind").getAsString()) && e.get("id").getAsInt() == 8029);
		}
	}

	@Test
	public void theRealDeathAndTheRealWalkOutReplayAsTwoRuns() throws Exception
	{
		recorder.setCaptureMode(true);
		tick = 2011;
		startLine(1);
		at(2016);
		bossAppears();
		levelStarts();
		at(2039);
		recorder.addDamageTaken(96);
		module.onDeath(recorder);
		at(2046);
		instanced = false;                      // respawned outside
		module.onChatMessage(game("Oh dear, you are dead!"), recorder);
		WidgetLoaded tabs = new WidgetLoaded();
		tabs.setGroupId(320);
		module.onWidgetLoaded(tabs, recorder);
		module.onNpcSpawned(8029, recorder);
		at(2052);
		module.onChatMessage(game("Payment has been taken from your bank: 1,000 x Coins"), recorder);

		JsonObject death = onlyRun();
		assertEquals("death", death.get("outcome").getAsString());
		assertEquals(1_000, death.get("death_fee").getAsInt());
		assertEquals("died", boundary(death, 0).get("result").getAsString());
		assertEquals(96, boundary(death, 0).get("damage_taken").getAsInt());
		boolean feeLineKept = false;
		for (JsonElement el : death.getAsJsonArray("unknown_events"))
		{
			JsonObject e = el.getAsJsonObject();
			String kind = e.get("kind").getAsString();
			assertFalse("ids from where the player respawned are not the boss area: " + e,
				!"chat".equals(kind) && e.get("tick").getAsInt() >= 2046);
			feeLineKept |= "chat".equals(kind) && e.get("detail").getAsString().startsWith("Payment");
		}
		assertTrue("the fee wording is still captured", feeLineKept);

		// Back in, then a teleport out before the delve is over.
		at(2068);
		instanced = true;
		at(2071);
		startLine(1);
		at(2075);
		module.onNpcSpawned(BOSS, recorder);
		levelStarts();
		inventory.put(SHARK, 9);
		at(2084);
		instanced = false;
		module.onNpcSpawned(5553, recorder);
		at(2110);

		List<String> lines = written();
		assertEquals(2, lines.size());
		JsonObject left = gson.fromJson(lines.get(1), JsonObject.class);
		assertEquals("unknown", left.get("outcome").getAsString());
		assertEquals(1, left.getAsJsonArray("boundaries").size());
		assertEquals("left", boundary(left, 0).get("result").getAsString());
		assertEquals(2075, boundary(left, 0).get("start_tick").getAsInt());
		assertEquals(-1, qty(boundary(left, 0).getAsJsonArray("inventory_diff"), SHARK));
		for (JsonElement el : left.getAsJsonArray("unknown_events"))
		{
			assertFalse("nothing from where the teleport went",
				"npc".equals(el.getAsJsonObject().get("kind").getAsString()));
		}
	}

	@Test
	public void theTitleGivesTheDelveNumber()
	{
		assertEquals(Integer.valueOf(2), DoomModule.parseLevel("Level 2 Complete!"));
		assertEquals(Integer.valueOf(14), DoomModule.parseLevel("<col=ff981f>Level 14 Complete!</col>"));
		assertNull(DoomModule.parseLevel("Complete!"));
		assertNull(DoomModule.parseLevel(null));
	}

	@Test
	public void theValueTextIsParsedHoweverItIsPunctuated()
	{
		assertEquals(Integer.valueOf(124_500), DoomModule.parseGp("Value: 124,500 GP"));
		assertEquals(Integer.valueOf(124_500), DoomModule.parseGp("124500"));
		assertEquals(Integer.valueOf(1), DoomModule.parseGp("Value: 1 GP"));
		assertEquals(Integer.valueOf(12_345_678), DoomModule.parseGp("Earned: 12 345 678 coins"));
		assertEquals("digits inside a colour tag are not the value",
			Integer.valueOf(900), DoomModule.parseGp("<col=ff9040>Value: 900 GP</col>"));
	}

	@Test
	public void unexpectedValueTextRecordsNothingRatherThanSomethingWrong()
	{
		assertNull(DoomModule.parseGp("Value: unknown"));
		assertNull(DoomModule.parseGp(""));
		assertNull(DoomModule.parseGp(null));
	}
}
