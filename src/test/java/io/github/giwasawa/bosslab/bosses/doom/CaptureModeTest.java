package io.github.giwasawa.bosslab.bosses.doom;

import io.github.giwasawa.bosslab.TestFiles;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.InventoryTracker;
import io.github.giwasawa.bosslab.core.JsonlWriter;
import io.github.giwasawa.bosslab.core.Pricer;
import io.github.giwasawa.bosslab.core.RunRecorder;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.game.ItemManager;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Capture mode has to work when the chat patterns are WRONG.
 *
 * <p>That is the whole point of it: the wiki documents no in-game message text, so the
 * delve patterns ship unverified and a capture session is how the real wording is
 * learned. There was a circular dependency here worth guarding against. Captured events
 * need an open run to live in, a run normally opens only once a delve line matches, and
 * a record with no boundaries used to be discarded. So a pattern that failed to match
 * produced an empty log and taught us nothing, in exactly the case we needed it most.
 */
public class CaptureModeTest
{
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
		Pricer pricer = new Pricer(itemManager);
		InventoryTracker tracker = new InventoryTracker(client, pricer);
		BossSpec spec = BossSpec.load(gson, "doom-of-mokhaiotl");

		writer = new JsonlWriter(TestFiles.rooted(folder.getRoot()), "doom-of-mokhaiotl", gson);
		// Run queued work inline, so the test does not race the background executor.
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

	/** What BossLabPlugin does when no module is active and a message arrives. */
	private boolean deliver(ChatMessage event)
	{
		if (!module.probeChat(event))
		{
			return false;
		}
		module.onEnterArea(recorder);
		module.onChatMessage(event, recorder);
		return true;
	}

	private void quietUntilRunCloses()
	{
		tick += 600;        // past DoomModule's quiet threshold
		module.onTick(recorder);
	}

	private List<String> written() throws IOException
	{
		File f = TestFiles.file(writer.currentFile());
		return f.exists() ? Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)
			: Collections.emptyList();
	}

	private JsonObject onlyRecord() throws IOException
	{
		List<String> lines = written();
		assertEquals("expected exactly one record", 1, lines.size());
		return gson.fromJson(lines.get(0), JsonObject.class);
	}

	private String capturedChat(JsonObject run)
	{
		JsonArray events = run.getAsJsonArray("unknown_events");
		assertNotNull("the record should carry captured events", events);
		StringBuilder all = new StringBuilder();
		for (JsonElement el : events)
		{
			JsonObject e = el.getAsJsonObject();
			if ("chat".equals(e.get("kind").getAsString()) && e.has("detail"))
			{
				all.append(e.get("detail").getAsString()).append("\n");
			}
		}
		return all.toString();
	}

	@Test
	public void aWrongPatternStillRecordsTheRealWording() throws Exception
	{
		recorder.setCaptureMode(true);

		// Wording the shipped pattern does not match: the colon has moved and the game
		// says "Floor" rather than "duration:". This is the failure we must survive.
		String real = "Delve level 7 complete! Floor duration 2:23 (personal best)";
		assertTrue("the module should still recognise its own boss", deliver(game(real)));

		quietUntilRunCloses();

		JsonObject run = onlyRecord();
		assertTrue("the raw text must reach the log so the pattern can be fixed",
			capturedChat(run).contains(real));
		assertEquals("no boundary was understood, which is the honest outcome",
			0, run.getAsJsonArray("boundaries").size());
		assertEquals("unknown", run.get("outcome").getAsString());
	}

	@Test
	public void aCorrectPatternRecordsTheBoundaryAndTheWordingBoth() throws Exception
	{
		recorder.setCaptureMode(true);

		String real = "Delve level: 7 duration: 2:23. Personal best: 2:20";
		assertTrue(deliver(game(real)));
		quietUntilRunCloses();

		JsonObject run = onlyRecord();
		JsonArray boundaries = run.getAsJsonArray("boundaries");
		assertEquals(1, boundaries.size());
		JsonObject b = boundaries.get(0).getAsJsonObject();
		assertEquals(7, b.get("index").getAsInt());
		assertEquals("cleared", b.get("result").getAsString());
		// The game's own timing beats our wall clock.
		assertEquals(143.0, b.get("duration_s").getAsDouble(), 0.001);
		assertTrue("a matched line is still worth recording verbatim",
			capturedChat(run).contains(real));
	}

	@Test
	public void withCaptureOffAnUnmatchedLineWritesNothing() throws Exception
	{
		recorder.setCaptureMode(false);

		deliver(game("Delve level 7 complete! Floor duration 2:23"));
		quietUntilRunCloses();

		// Everyday play should not accumulate records for lines we cannot read.
		assertTrue("nothing should be written", written().isEmpty());
	}

	@Test
	public void captureModeDoesNotRecordAnythingOutsideTheBossArea() throws Exception
	{
		recorder.setCaptureMode(true);

		// Ordinary chatter elsewhere in the game must not latch the module on, so no
		// location or activity outside the boss area is ever written.
		assertFalse(deliver(game("You feel a surge of power.")));
		assertFalse(deliver(game("Oh dear, you are dead!")));

		assertTrue(written().isEmpty());
	}

	@Test
	public void theDeepDelveLineAlsoIdentifiesTheArea() throws Exception
	{
		recorder.setCaptureMode(true);
		assertTrue(deliver(game("Deep delves completed: 12")));
		quietUntilRunCloses();
		assertEquals(12, onlyRecord().get("deep_delves_completed").getAsInt());
	}

	@Test
	public void colouredMessagesStillMatch() throws Exception
	{
		recorder.setCaptureMode(true);

		// Game messages arrive carrying the game's own colour markup. Matching the raw
		// text would fail on any line the game decides to colour, so the tags come off
		// before the patterns run.
		String coloured = "<col=ef1020>Delve level: 7 duration: 2:23. "
			+ "Personal best: 2:20</col>";
		assertTrue("the probe must see through the markup too", deliver(game(coloured)));
		quietUntilRunCloses();

		JsonObject run = onlyRecord();
		JsonArray boundaries = run.getAsJsonArray("boundaries");
		assertEquals(1, boundaries.size());
		assertEquals(7, boundaries.get(0).getAsJsonObject().get("index").getAsInt());
		assertEquals(143.0,
			boundaries.get(0).getAsJsonObject().get("duration_s").getAsDouble(), 0.001);
		// The capture keeps the markup, because that is what has to be matched in the end.
		assertTrue("the raw form is what gets recorded",
			capturedChat(run).contains("<col=ef1020>"));
	}

	@Test
	public void capturedEventsAreCapped() throws Exception
	{
		recorder.setCaptureMode(true);
		deliver(game("Delve level: 1 duration: 0:40. Personal best: 0:40"));
		for (int i = 0; i < 600; i++)
		{
			module.onChatMessage(game("noise " + i), recorder);
		}
		quietUntilRunCloses();

		// A mis-set capture mode must not grow a log without bound.
		int events = onlyRecord().getAsJsonArray("unknown_events").size();
		assertTrue("capped, got " + events, events <= 400);
	}
}
