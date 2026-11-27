package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.TestFiles;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneOffset;
import java.time.YearMonth;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * File handling: appending, rotation, and the keep-raw-months prune.
 *
 * <p>The prune is destructive, so its arithmetic is pinned here. Totals must be baked in
 * before the diffs they came from are dropped, or the gp figures would be lost.
 */
public class JsonlWriterTest
{
	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Gson gson;
	private JsonlWriter writer;
	private File base;

	@Before
	public void setUp()
	{
		gson = new Gson();
		base = folder.getRoot();
		writer = new JsonlWriter(TestFiles.rooted(base), "doom-of-mokhaiotl", gson);
	}

	/** A run with two delves: loot of 10,000, supplies of 3,000. */
	private String claimRun(String id)
	{
		return "{\"run_id\":\"" + id + "\",\"boss\":\"doom-of-mokhaiotl\","
			+ "\"started_at\":\"2020-01-05T10:00:00Z\",\"outcome\":\"claim\","
			+ "\"depth_reached\":2,\"boundaries\":["
			+ "{\"index\":1,\"result\":\"cleared\",\"duration_s\":40,"
			+ "  \"loot\":[{\"id\":453,\"q\":40,\"p\":150}],"
			+ "  \"inventory_diff\":[{\"id\":385,\"q\":-1,\"p\":1000}]},"
			+ "{\"index\":2,\"result\":\"cleared\",\"duration_s\":50,"
			+ "  \"loot\":[{\"id\":560,\"q\":20,\"p\":200}],"
			+ "  \"inventory_diff\":[{\"id\":385,\"q\":-2,\"p\":1000},"
			+ "                      {\"id\":453,\"q\":40,\"p\":150}]}],"
			+ "\"inventory_start\":[{\"id\":385,\"q\":12,\"p\":1000}],"
			+ "\"unknown_events\":[{\"kind\":\"chat\",\"tick\":1,\"detail\":\"x\"}]}";
	}

	/** A death: kept nothing, forfeited 250,000, paid a 100,000 fee, used 4,000 of supplies. */
	private String deathRun(String id)
	{
		return "{\"run_id\":\"" + id + "\",\"boss\":\"doom-of-mokhaiotl\","
			+ "\"started_at\":\"2020-01-06T10:00:00Z\",\"outcome\":\"death\","
			+ "\"depth_reached\":2,\"death_fee\":100000,\"chest_value_last\":250000,"
			+ "\"boundaries\":["
			+ "{\"index\":1,\"result\":\"cleared\",\"duration_s\":40,"
			+ "  \"loot\":[{\"id\":453,\"q\":40,\"p\":150}],"
			+ "  \"inventory_diff\":[{\"id\":385,\"q\":-4,\"p\":1000}]},"
			+ "{\"index\":2,\"result\":\"died\",\"duration_s\":30}]}";
	}

	private File writeOldMonth(String name, boolean gzip, String... lines) throws IOException
	{
		base.mkdirs();
		File dir = new File(base, "doom-of-mokhaiotl");
		dir.mkdirs();
		File f = new File(dir, name);
		try (Writer w = new OutputStreamWriter(
			gzip ? new GZIPOutputStream(new FileOutputStream(f)) : new FileOutputStream(f),
			StandardCharsets.UTF_8))
		{
			for (String line : lines)
			{
				w.write(line);
				w.write("\n");
			}
		}
		return f;
	}

	private JsonObject firstRecord(File f) throws IOException
	{
		List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
		return gson.fromJson(lines.get(0), JsonObject.class);
	}

	@Test
	public void appendsOnePerLineIntoTheCurrentMonth() throws IOException
	{
		writer.append(new int[]{1, 2});
		writer.append(new int[]{3});
		File f = TestFiles.file(writer.currentFile());
		assertTrue(f.exists());
		assertTrue(f.getName().startsWith("runs-"));
		assertEquals(2, TestFiles.lines(writer.currentFile()).size());
	}

	@Test
	public void theFileNameSaysNothingAboutTheAccount()
	{
		// Section 2.3: file names are generic and never contain the character name.
		writer.append(new int[]{1});
		String name = TestFiles.file(writer.currentFile()).getName();
		assertTrue(name.matches("runs-\\d{4}-\\d{2}\\.jsonl"));
	}

	@Test
	public void rotationCompressesAPreviousMonthAndLeavesTheCurrentOneAlone() throws Exception
	{
		writeOldMonth("runs-2020-01.jsonl", false, claimRun("old"));
		writer.append(new int[]{1});
		File current = TestFiles.file(writer.currentFile());

		writer.rotate();

		File dir = new File(base, "doom-of-mokhaiotl");
		assertFalse("the old month is no longer plain",
			new File(dir, "runs-2020-01.jsonl").exists());
		assertTrue("it is now compressed", new File(dir, "runs-2020-01.jsonl.gz").exists());
		assertTrue("the current month is untouched", current.exists());
	}

	@Test
	public void pruningIsOffByDefault() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, claimRun("a"));
		writer.prune(0);
		assertFalse("0 months means keep everything forever",
			firstRecord(f).has("pruned"));
	}

	@Test
	public void pruningLeavesRecentMonthsAlone() throws Exception
	{
		String recent = "runs-" + YearMonth.now(ZoneOffset.UTC).minusMonths(1) + ".jsonl";
		File f = writeOldMonth(recent, false, claimRun("a"));
		writer.prune(6);
		assertFalse(firstRecord(f).has("pruned"));
	}

	@Test
	public void pruningBakesTheTotalsInBeforeDroppingTheDetail() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, claimRun("a"));

		writer.prune(1);

		JsonObject run = firstRecord(f);
		assertTrue(run.get("pruned").getAsBoolean());
		JsonObject totals = run.getAsJsonObject("totals");
		// loot 40x150 + 20x200 = 10,000. Supplies: 3 sharks at 1,000 = 3,000.
		// The 40 coal arriving in the diff is loot, not a supply, so it does not count.
		assertEquals(10_000, totals.get("loot").getAsLong());
		assertEquals(3_000, totals.get("supplies").getAsLong());
		assertEquals(0, totals.get("loot_lost").getAsLong());
		assertEquals(7_000, totals.get("net").getAsLong());
	}

	@Test
	public void pruningRemovesTheRawDetailButKeepsTheSummary() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, claimRun("a"));

		writer.prune(1);

		JsonObject run = firstRecord(f);
		assertFalse(run.has("inventory_start"));
		assertFalse(run.has("unknown_events"));
		JsonObject first = run.getAsJsonArray("boundaries").get(0).getAsJsonObject();
		assertFalse(first.has("loot"));
		assertFalse(first.has("inventory_diff"));
		// The summary of the run survives, so timings and outcomes still work.
		assertEquals("claim", run.get("outcome").getAsString());
		assertEquals(2, run.get("depth_reached").getAsInt());
		assertEquals(2, run.getAsJsonArray("boundaries").size());
		assertEquals(40, first.get("duration_s").getAsInt());
		assertEquals("cleared", first.get("result").getAsString());
	}

	@Test
	public void aPrunedDeathKeepsNothingAndStillPaysTheFee() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, deathRun("d"));

		writer.prune(1);

		JsonObject totals = firstRecord(f).getAsJsonObject("totals");
		assertEquals("a death keeps nothing", 0, totals.get("loot").getAsLong());
		assertEquals("the chest value is what was forfeited",
			250_000, totals.get("loot_lost").getAsLong());
		assertEquals(4_000, totals.get("supplies").getAsLong());
		assertEquals("minus supplies, minus the fee",
			-104_000, totals.get("net").getAsLong());
	}

	@Test
	public void pruningIsIdempotent() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, claimRun("a"));
		writer.prune(1);
		long net = firstRecord(f).getAsJsonObject("totals").get("net").getAsLong();

		writer.prune(1);

		// A second pass must not recompute totals from diffs that are no longer there,
		// which would zero them out.
		assertEquals(net, firstRecord(f).getAsJsonObject("totals").get("net").getAsLong());
		assertEquals(7_000, net);
	}

	@Test
	public void anAlreadyCompressedMonthIsPrunedInPlace() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl.gz", true, claimRun("a"), claimRun("b"));

		writer.prune(1);

		assertTrue("still compressed", f.exists() && f.getName().endsWith(".gz"));
		// Read it back through the engine-facing path: gzip in, two pruned records out.
		try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
			new java.util.zip.GZIPInputStream(new java.io.FileInputStream(f)),
			StandardCharsets.UTF_8)))
		{
			int n = 0;
			String line;
			while ((line = r.readLine()) != null)
			{
				if (line.trim().isEmpty())
				{
					continue;
				}
				assertTrue(gson.fromJson(line, JsonObject.class).get("pruned").getAsBoolean());
				n++;
			}
			assertEquals(2, n);
		}
	}

	@Test
	public void anUnparseableLineIsKeptRatherThanDiscarded() throws Exception
	{
		File f = writeOldMonth("runs-2020-01.jsonl", false, "{not json", claimRun("a"));

		writer.prune(1);

		List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
		assertEquals(2, lines.size());
		assertEquals("a damaged line is a player's data too, so it stays",
			"{not json", lines.get(0));
	}

	@Test
	public void anUnpricedItemContributesNothingRatherThanAGuess() throws Exception
	{
		String run = "{\"run_id\":\"u\",\"outcome\":\"claim\",\"depth_reached\":1,"
			+ "\"boundaries\":[{\"index\":1,\"result\":\"cleared\","
			+ "\"loot\":[{\"id\":999,\"q\":5,\"p\":null,\"src\":\"missing\"},"
			+ "          {\"id\":453,\"q\":10,\"p\":150}],"
			+ "\"inventory_diff\":[]}]}";
		File f = writeOldMonth("runs-2020-01.jsonl", false, run);

		writer.prune(1);

		assertEquals(1_500,
			firstRecord(f).getAsJsonObject("totals").get("loot").getAsLong());
	}

	@Test
	public void runsTodayCountsTheWrittenFieldNameAndTheGivenWindow() throws IOException
	{
		// The panel's count used to look for "startedAt", which is the Java field name,
		// in a file that holds "started_at". It could only ever say zero.
		String month = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM")
			.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC));
		writeOldMonth("runs-" + month + ".jsonl", false,
			"{\"run_id\":\"a\",\"started_at\":\"" + month + "-10T02:59:59Z\"}",
			"{\"run_id\":\"b\",\"started_at\":\"" + month + "-10T03:00:00Z\"}",
			"{\"run_id\":\"c\",\"started_at\":\"" + month + "-10T23:30:00Z\"}",
			"{\"run_id\":\"d\",\"started_at\":\"" + month + "-11T03:00:00Z\"}");

		// A player's day at UTC-3: from 03:00Z to 03:00Z the next day.
		java.time.Instant from = java.time.Instant.parse(month + "-10T03:00:00Z");
		assertEquals(2, writer.countBetween(from, from.plusSeconds(86_400)));
	}

	@Test
	public void exportGathersEveryMonthOldestFirstIncludingCompressedOnes() throws IOException
	{
		writeOldMonth("runs-2020-02.jsonl", false, claimRun("b1"), "", claimRun("b2"));
		writeOldMonth("runs-2020-01.jsonl.gz", true, claimRun("a1"));
		// Not a log: a rotation that was interrupted must not be exported.
		writeOldMonth("runs-2020-03.jsonl.gz.part", false, claimRun("junk"));
		writer.append(gson.fromJson(claimRun("c1"), JsonObject.class));

		StringBuilder out = new StringBuilder();
		assertEquals(4, writer.exportTo(out));

		String[] lines = out.toString().split("\n");
		assertEquals(4, lines.length);
		String[] ids = {"a1", "b1", "b2", "c1"};
		for (int i = 0; i < ids.length; i++)
		{
			assertEquals(ids[i], gson.fromJson(lines[i], JsonObject.class).get("run_id").getAsString());
		}
		// The lines are the ones on disk, untouched.
		assertEquals(claimRun("b1"), lines[1]);
	}

	@Test
	public void exportOfAnEmptyFolderIsEmpty()
	{
		StringBuilder out = new StringBuilder();
		assertEquals(0, writer.exportTo(out));
		assertEquals(0, out.length());
	}
}
