package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.TestFiles;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.giwasawa.bosslab.core.model.BoundaryRecord;
import io.github.giwasawa.bosslab.core.model.LoggedItem;
import io.github.giwasawa.bosslab.core.model.RunRecord;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The plugin's file format has to match {@code data/schema/run-log.schema.json}, because
 * that schema is also what the Python engine reads.
 *
 * <p>This exists because of a real bug. Gson names fields after the Java field by
 * default, so the plugin was writing {@code runId}, {@code startedAt} and
 * {@code unknownEvents} while the schema and the engine expected {@code run_id},
 * {@code started_at} and {@code unknown_events}. Nothing downstream could have read a
 * single line. Neither test suite caught it: the Java tests read Java names and the
 * Python tests used hand-written snake_case fixtures, so each side agreed with itself.
 *
 * <p>The guard is to compare what the writer actually emits against the schema's own
 * property names, so the two cannot drift apart again.
 */
public class WireFormatTest
{
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Gson gson;
	private JsonlWriter writer;
	private JsonObject schema;

	@Before
	public void setUp() throws IOException
	{
		gson = new Gson();
		writer = new JsonlWriter(TestFiles.rooted(folder.getRoot()), "doom-of-mokhaiotl", gson);
		schema = readSchema("run-log.schema.json");
	}

	/**
	 * Tests run with the Gradle project directory as the working directory. In the
	 * development repository that is plugin/, with the schemas one level up; in the
	 * published plugin repository the project is the root and they sit beside it.
	 */
	private JsonObject readSchema(String name) throws IOException
	{
		File f = new File("data/schema/" + name);
		if (!f.exists())
		{
			f = new File("../data/schema/" + name);
		}
		assertTrue("cannot find " + f.getAbsolutePath(), f.exists());
		try (FileReader r = new FileReader(f))
		{
			return gson.fromJson(r, JsonObject.class);
		}
	}

	private Set<String> propertyNames(JsonObject node)
	{
		Set<String> out = new TreeSet<>();
		JsonObject props = node.getAsJsonObject("properties");
		if (props != null)
		{
			out.addAll(props.keySet());
		}
		return out;
	}

	/** A record with every field populated, so nothing is skipped as null. */
	private RunRecord fullRecord()
	{
		RunRecord run = new RunRecord();
		run.pluginVersion = "test";
		run.boss = "doom-of-mokhaiotl";
		run.specVersion = "2026-11-26";
		run.referenceVersion = "2026-11-26";
		run.runId = "abc123";
		run.startedAt = "2026-11-26T20:00:00Z";
		run.endedAt = "2026-11-26T20:15:00Z";
		run.startTick = 100;
		run.endTick = 900;
		run.outcome = "death";
		run.depthReached = 9;
		run.deathFee = 100000;
		run.chestValueLast = 250000;

		LoggedItem item = new LoggedItem(385, -3, 1100,
			LoggedItem.PriceSource.ITEM_MANAGER, null);
		LoggedItem crafted = new LoggedItem(31109, 1, 37442400,
			LoggedItem.PriceSource.CRAFTED, Boolean.TRUE);

		BoundaryRecord b = new BoundaryRecord(9);
		b.label = "8+";
		b.result = "died";
		b.startTick = 100;
		b.endTick = 400;
		b.startedAt = "2026-11-26T20:00:00Z";
		b.endedAt = "2026-11-26T20:05:00Z";
		b.durationS = 300.0;
		b.idleS = 18.0;
		b.chestValueGp = 250000;
		b.damageTaken = 95;
		b.prayerUsed = 40;
		b.loot.add(item);
		b.loot.add(crafted);
		b.inventoryDiff.add(item);
		b.equipmentDiff.add(item);
		b.runePouchDiff.add(item);
		b.uniques.add("cloth");
		run.boundaries.add(b);

		run.inventoryStart.add(item);
		run.equipmentStart.add(item);
		run.runePouchStart.add(item);

		RunRecord.PbLine pb = new RunRecord.PbLine();
		pb.delve = 9;
		pb.durationS = 300.0;
		pb.pbS = 290.0;
		pb.isNewPb = Boolean.FALSE;
		run.pbLines.add(pb);

		run.deepDelvesCompleted = 4;
		run.unknownEvents.add(new RunRecord.UnknownEvent("chat", 123, null, "some text"));

		RunRecord.Totals totals = new RunRecord.Totals();
		totals.loot = 0;
		totals.lootLost = 250000;
		totals.supplies = 3300;
		totals.net = -103300;
		run.totals = totals;
		run.pruned = Boolean.TRUE;
		return run;
	}

	private JsonObject writeAndRead(RunRecord run) throws IOException
	{
		writer.append(run);
		List<String> lines = Files.readAllLines(TestFiles.file(writer.currentFile()).toPath(),
			StandardCharsets.UTF_8);
		assertEquals(1, lines.size());
		return gson.fromJson(lines.get(0), JsonObject.class);
	}

	/**
	 * Also dump a record where the Python validator can reach it.
	 *
	 * <p>The assertions in this class compare the writer against the schema from the
	 * Java side. CI then runs {@code tools/validate.py --logs plugin/build/wire-sample}
	 * over this file, so the format is checked by the very code that will read it in
	 * anger. That is the only check that can catch the two sides agreeing with
	 * themselves but not with each other.
	 */
	@Test
	public void dumpARecordForThePythonValidator() throws Exception
	{
		File dir = new File("build/wire-sample");
		assertTrue(dir.exists() || dir.mkdirs());
		JsonlWriter out = new JsonlWriter(TestFiles.rooted(dir), "doom-of-mokhaiotl", gson);
		File target = TestFiles.file(out.currentFile());
		if (target.exists())
		{
			assertTrue(target.delete());
		}
		// Both shapes the engine has to handle: a full record and a pruned one.
		RunRecord full = fullRecord();
		full.totals = null;
		full.pruned = null;
		full.outcome = "claim";
		full.deathFee = null;
		full.chestValueLast = null;
		out.append(full);
		out.append(fullRecord());
		assertEquals(2, TestFiles.lines(out.currentFile()).size());
	}

	@Test
	public void everyFieldTheWriterEmitsIsInTheSchema() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		Set<String> allowed = propertyNames(schema);

		Set<String> unexpected = new TreeSet<>(written.keySet());
		unexpected.removeAll(allowed);
		assertEquals("the writer emits field(s) the schema does not define, so the "
			+ "engine would reject the record", new TreeSet<String>(), unexpected);
	}

	@Test
	public void theWriterEmitsEveryFieldTheSchemaRequires() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		JsonArray required = schema.getAsJsonArray("required");
		List<String> missing = new ArrayList<>();
		for (JsonElement el : required)
		{
			if (!written.has(el.getAsString()))
			{
				missing.add(el.getAsString());
			}
		}
		assertEquals("required schema field(s) are not being written",
			new ArrayList<String>(), missing);
	}

	@Test
	public void boundaryFieldsMatchTheSchema() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		JsonObject boundaryDef = schema.getAsJsonObject("$defs").getAsJsonObject("boundary");
		Set<String> allowed = propertyNames(boundaryDef);

		JsonObject b = written.getAsJsonArray("boundaries").get(0).getAsJsonObject();
		Set<String> unexpected = new TreeSet<>(b.keySet());
		unexpected.removeAll(allowed);
		assertEquals("a boundary emits field(s) the schema does not define",
			new TreeSet<String>(), unexpected);
	}

	@Test
	public void itemStackFieldsMatchTheSharedDefinition() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		Set<String> allowed = propertyNames(
			readSchema("item-stack.defs.json").getAsJsonObject("$defs")
				.getAsJsonObject("itemStack"));

		Set<String> seen = new HashSet<>();
		JsonObject b = written.getAsJsonArray("boundaries").get(0).getAsJsonObject();
		for (String field : new String[]{"loot", "inventory_diff", "equipment_diff",
			"rune_pouch_diff"})
		{
			for (JsonElement el : b.getAsJsonArray(field))
			{
				seen.addAll(el.getAsJsonObject().keySet());
			}
		}
		assertFalse("no stacks were inspected", seen.isEmpty());

		Set<String> unexpected = new TreeSet<>(seen);
		unexpected.removeAll(allowed);
		assertEquals("an item stack emits field(s) the shared definition does not allow",
			new TreeSet<String>(), unexpected);
	}

	@Test
	public void theKeysAreSnakeCaseNotJavaFieldNames() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		// Spelled out, because this is the exact bug being guarded against.
		assertTrue(written.has("run_id"));
		assertTrue(written.has("started_at"));
		assertTrue(written.has("depth_reached"));
		assertTrue(written.has("unknown_events"));
		assertTrue(written.has("schema_version"));
		assertFalse(written.has("runId"));
		assertFalse(written.has("startedAt"));
		assertFalse(written.has("depthReached"));
		assertFalse(written.has("unknownEvents"));
		assertFalse(written.has("schemaVersion"));

		JsonObject b = written.getAsJsonArray("boundaries").get(0).getAsJsonObject();
		assertTrue(b.has("duration_s"));
		assertTrue(b.has("idle_s"));
		assertTrue(b.has("inventory_diff"));
		assertFalse(b.has("durationS"));
		assertFalse(b.has("inventoryDiff"));

		JsonObject totals = written.getAsJsonObject("totals");
		assertTrue(totals.has("loot_lost"));
		assertFalse(totals.has("lootLost"));
	}

	@Test
	public void itemStacksKeepTheirShortExplicitNames() throws Exception
	{
		// An explicit @SerializedName beats the naming policy, so the compact keys that
		// keep a run inside its storage budget are not expanded back out.
		JsonObject written = writeAndRead(fullRecord());
		JsonObject stack = written.getAsJsonArray("boundaries").get(0).getAsJsonObject()
			.getAsJsonArray("inventory_diff").get(0).getAsJsonObject();
		assertTrue(stack.has("id"));
		assertTrue(stack.has("q"));
		assertTrue(stack.has("p"));
		assertFalse("item_id would be the naming policy leaking through",
			stack.has("item_id"));
		assertFalse(stack.has("price_each"));
	}

	@Test
	public void theCommonPriceSourceIsLeftOutAndTheRareOnesAreNot() throws Exception
	{
		JsonObject written = writeAndRead(fullRecord());
		JsonArray loot = written.getAsJsonArray("boundaries").get(0).getAsJsonObject()
			.getAsJsonArray("loot");

		JsonObject fromItemManager = loot.get(0).getAsJsonObject();
		assertFalse("an ItemManager price is the common case and carries no src",
			fromItemManager.has("src"));

		JsonObject fromRule = loot.get(1).getAsJsonObject();
		assertEquals("crafted", fromRule.get("src").getAsString());
		assertTrue("a noted stack says so", fromRule.get("n").getAsBoolean());
	}

	@Test
	public void noFieldLooksLikePersonalData() throws Exception
	{
		// Section 2.3 is non-negotiable. The same check the Python validator runs, so a
		// leak fails here too rather than only after a real session.
		Set<String> banned = new HashSet<>(java.util.Arrays.asList(
			"rsn", "username", "user", "playername", "player", "account", "accounthash",
			"hash", "email", "ip", "ipaddress", "displayname", "display", "login",
			"character", "charactername"));
		List<String> hits = new ArrayList<>();
		collectKeys(writeAndRead(fullRecord()), "", banned, hits);
		assertEquals("a field name looks like personal data", new ArrayList<String>(), hits);
	}

	private void collectKeys(JsonElement node, String trail, Set<String> banned,
							 List<String> hits)
	{
		if (node.isJsonObject())
		{
			for (String key : node.getAsJsonObject().keySet())
			{
				for (String word : key.toLowerCase().split("[^a-z0-9]+"))
				{
					if (banned.contains(word))
					{
						hits.add(trail + "/" + key);
					}
				}
				collectKeys(node.getAsJsonObject().get(key), trail + "/" + key, banned, hits);
			}
		}
		else if (node.isJsonArray())
		{
			for (JsonElement el : node.getAsJsonArray())
			{
				collectKeys(el, trail, banned, hits);
			}
		}
	}
}
