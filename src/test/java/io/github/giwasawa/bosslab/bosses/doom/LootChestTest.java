package io.github.giwasawa.bosslab.bosses.doom;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.InventoryTracker;
import io.github.giwasawa.bosslab.core.JsonlWriter;
import io.github.giwasawa.bosslab.core.Pricer;
import io.github.giwasawa.bosslab.core.RunRecorder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.ItemComposition;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.widgets.Widget;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Reading the loot chest.
 *
 * <p>The component ids come from {@code InterfaceID$DomEndLevelUi} in RuneLite's gameval
 * constants, which are generated from the game cache, so they did not need a capture
 * session to discover. What still needs pinning is the behaviour around them: the read
 * has to wait a tick for the interface to be built, the chest must replace rather than
 * add to loot inferred from the inventory diff, and an unexpected wording in the value
 * text must record nothing rather than something wrong.
 */
public class LootChestTest
{
	private static final int CHEST_GROUP = 919;
	private static final int LOOT_CONTENTS = 60227603;
	private static final int LOOT_VALUE = 60227604;

	private static final int COAL = 453;
	private static final int DEATH_RUNE = 560;

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Client client;
	private RunRecorder recorder;
	private JsonlWriter writer;
	private DoomModule module;
	private Gson gson;
	private int tick;

	@Before
	public void setUp() throws Exception
	{
		gson = new Gson();
		client = Mockito.mock(Client.class);
		Mockito.when(client.getTickCount()).thenAnswer(i -> tick);

		ItemManager itemManager = Mockito.mock(ItemManager.class);
		for (int id : new int[]{COAL, DEATH_RUNE})
		{
			ItemComposition comp = Mockito.mock(ItemComposition.class);
			Mockito.when(comp.isTradeable()).thenReturn(true);
			Mockito.when(comp.getNote()).thenReturn(-1);
			Mockito.when(comp.getName()).thenReturn("item" + id);
			Mockito.when(itemManager.getItemComposition(id)).thenReturn(comp);
		}
		Mockito.when(itemManager.getItemPrice(COAL)).thenReturn(150L);
		Mockito.when(itemManager.getItemPrice(DEATH_RUNE)).thenReturn(200L);

		InventoryTracker tracker = new InventoryTracker(client, new Pricer(itemManager));
		BossSpec spec = BossSpec.load(gson, "doom-of-mokhaiotl");
		writer = new JsonlWriter(folder.getRoot(), "doom-of-mokhaiotl", gson);

		ScheduledExecutorService executor = Mockito.mock(ScheduledExecutorService.class);
		Mockito.doAnswer(i -> {
			((Runnable) i.getArgument(0)).run();
			return null;
		}).when(executor).execute(Mockito.any(Runnable.class));

		recorder = new RunRecorder(client, tracker, spec, writer, executor, "test", f -> {
		});
		module = new DoomModule();
	}

	private ChatMessage game(String message)
	{
		ChatMessage e = new ChatMessage();
		e.setType(ChatMessageType.GAMEMESSAGE);
		e.setMessage(message);
		return e;
	}

	private Widget itemWidget(int itemId, int qty)
	{
		Widget w = Mockito.mock(Widget.class);
		Mockito.when(w.getItemId()).thenReturn(itemId);
		Mockito.when(w.getItemQuantity()).thenReturn(qty);
		return w;
	}

	private void chestShows(String valueText, Widget... items)
	{
		Widget contents = Mockito.mock(Widget.class);
		Mockito.when(contents.getDynamicChildren()).thenReturn(items);
		Mockito.when(client.getWidget(LOOT_CONTENTS)).thenReturn(contents);

		Widget value = Mockito.mock(Widget.class);
		Mockito.when(value.isHidden()).thenReturn(false);
		Mockito.when(value.getText()).thenReturn(valueText);
		Mockito.when(client.getWidget(LOOT_VALUE)).thenReturn(value);
	}

	private void chestLoads()
	{
		WidgetLoaded e = new WidgetLoaded();
		e.setGroupId(CHEST_GROUP);
		module.onWidgetLoaded(e, recorder);
	}

	private void startRunAtDelve(int delve)
	{
		module.onEnterArea(recorder);
		module.onChatMessage(game("Delve level: " + delve + " duration: 1:00. Personal best: 1:00"),
			recorder);
	}

	private JsonObject finish() throws IOException
	{
		tick += 600;
		module.onTick(recorder);
		List<String> lines = Files.readAllLines(writer.currentFile().toPath(),
			StandardCharsets.UTF_8);
		assertEquals(1, lines.size());
		return gson.fromJson(lines.get(0), JsonObject.class);
	}

	private JsonObject lastBoundary(JsonObject run)
	{
		JsonArray b = run.getAsJsonArray("boundaries");
		return b.get(b.size() - 1).getAsJsonObject();
	}

	@Test
	public void theChestIsReadOnTheTickAfterItLoads() throws Exception
	{
		startRunAtDelve(1);
		chestShows("Value: 124,500 GP", itemWidget(COAL, 40), itemWidget(DEATH_RUNE, 60));

		chestLoads();
		// Nothing yet: on the load tick the interface is not built, so its children
		// hold no items. Reading here is the bug this guards against.
		module.onTick(recorder);

		tick++;
		module.onTick(recorder);

		JsonObject run = finish();
		JsonArray loot = lastBoundary(run).getAsJsonArray("loot");
		assertEquals(2, loot.size());
		assertEquals(COAL, loot.get(0).getAsJsonObject().get("id").getAsInt());
		assertEquals(40, loot.get(0).getAsJsonObject().get("q").getAsInt());
		assertEquals(150, loot.get(0).getAsJsonObject().get("p").getAsInt());
	}

	@Test
	public void theChestsOwnTotalIsKeptAlongsideOurs() throws Exception
	{
		startRunAtDelve(1);
		chestShows("Value: 124,500 GP", itemWidget(COAL, 40));
		chestLoads();
		tick++;
		module.onTick(recorder);

		JsonObject run = finish();
		assertEquals(124_500, lastBoundary(run).get("chest_value_gp").getAsInt());
	}

	@Test
	public void theRunningTotalIsCarriedForwardForADeath() throws Exception
	{
		// A death opens no chest, so what was forfeited is whatever the last chest said.
		startRunAtDelve(1);
		chestShows("Value: 300,000 GP", itemWidget(COAL, 40));
		chestLoads();
		tick++;
		module.onTick(recorder);

		module.onDeath(recorder);

		List<String> lines = Files.readAllLines(writer.currentFile().toPath(),
			StandardCharsets.UTF_8);
		JsonObject run = gson.fromJson(lines.get(0), JsonObject.class);
		assertEquals("death", run.get("outcome").getAsString());
		assertEquals(300_000, run.get("chest_value_last").getAsInt());
	}

	@Test
	public void anEmptyChestRecordsNoLootRatherThanFailing() throws Exception
	{
		startRunAtDelve(1);
		chestShows("Value: 0 GP");
		chestLoads();
		tick++;
		module.onTick(recorder);

		assertEquals(0, lastBoundary(finish()).getAsJsonArray("loot").size());
	}

	@Test
	public void aMissingChestWidgetIsHarmless() throws Exception
	{
		startRunAtDelve(1);
		// getWidget returns null, as it does when the interface is not open.
		chestLoads();
		tick++;
		module.onTick(recorder);

		JsonObject run = finish();
		assertEquals(0, lastBoundary(run).getAsJsonArray("loot").size());
	}

	@Test
	public void theValueTextIsParsedHoweverItIsPunctuated()
	{
		assertEquals(Integer.valueOf(124_500), DoomModule.parseGp("Value: 124,500 GP"));
		assertEquals(Integer.valueOf(124_500), DoomModule.parseGp("124500"));
		assertEquals(Integer.valueOf(1), DoomModule.parseGp("Value: 1 GP"));
		assertEquals(Integer.valueOf(12_345_678), DoomModule.parseGp("Earned: 12 345 678 coins"));
	}

	@Test
	public void unexpectedValueTextRecordsNothingRatherThanSomethingWrong()
	{
		// The wording is unconfirmed, so a format we cannot read must yield null.
		assertNull(DoomModule.parseGp("Value: unknown"));
		assertNull(DoomModule.parseGp(""));
		assertNull(DoomModule.parseGp(null));
	}

	@Test
	public void anotherInterfaceOpeningIsIgnored() throws Exception
	{
		startRunAtDelve(1);
		chestShows("Value: 999 GP", itemWidget(COAL, 1));

		WidgetLoaded other = new WidgetLoaded();
		other.setGroupId(123);           // the bank, say
		module.onWidgetLoaded(other, recorder);
		tick++;
		module.onTick(recorder);

		// No chest was loaded, so nothing should have been read from one.
		assertEquals(0, lastBoundary(finish()).getAsJsonArray("loot").size());
	}
}
