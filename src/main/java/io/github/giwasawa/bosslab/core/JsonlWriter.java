package io.github.giwasawa.bosslab.core;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import lombok.extern.slf4j.Slf4j;

/**
 * Appends run records to disk, one JSON object per line.
 *
 * <p>Layout, from section 2.4:
 * <pre>
 *   &lt;RuneLite dir&gt;/osrs-boss-lab/&lt;boss-id&gt;/runs-YYYY-MM.jsonl
 *   &lt;RuneLite dir&gt;/osrs-boss-lab/&lt;boss-id&gt;/runs-YYYY-MM.jsonl.gz   (previous months)
 * </pre>
 *
 * <p>File names are generic and never contain the character name. One file per month;
 * when the month turns over, the previous one is gzipped.
 *
 * <p>Every method here is meant to run on RuneLite's injected background executor,
 * never on the client thread, so the game never stutters on a write.
 */
@Slf4j
public class JsonlWriter
{
	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");

	private final File bossDir;
	private final Gson gson;

	public JsonlWriter(File baseDir, String bossId, Gson gson)
	{
		this.bossDir = new File(baseDir, bossId);
		// Records go out with snake_case field names, which is what
		// data/schema/run-log.schema.json defines and what the Python engine reads.
		// Left to itself Gson would use the Java field names, and nothing downstream
		// could read a single line. Doing it here means no caller can get it wrong.
		// An explicit @SerializedName still wins, so the short item-stack keys stand.
		this.gson = gson.newBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.create();
	}

	public File directory()
	{
		return bossDir;
	}

	public File currentFile()
	{
		return new File(bossDir, "runs-" + MONTH.format(ZonedDateTime.now(ZoneOffset.UTC)) + ".jsonl");
	}

	/**
	 * Append one record. Called on the background executor.
	 *
	 * @return the file written, or null if the write failed
	 */
	public File append(Object record)
	{
		if (!bossDir.exists() && !bossDir.mkdirs())
		{
			log.warn("boss lab could not create {}", bossDir);
			return null;
		}
		File target = currentFile();
		String line = gson.toJson(record) + "\n";
		try (Writer w = Files.newBufferedWriter(target.toPath(), StandardCharsets.UTF_8,
			StandardOpenOption.CREATE, StandardOpenOption.APPEND))
		{
			w.write(line);
		}
		catch (IOException e)
		{
			log.warn("boss lab could not write {}", target, e);
			return null;
		}
		return target;
	}

	/**
	 * Gzip any month that is not the current one and is not compressed yet.
	 *
	 * <p>Called on the background executor, at startup and after each write, so a long
	 * session that crosses a month boundary still rotates.
	 */
	public void rotate()
	{
		File[] files = bossDir.listFiles((d, n) -> n.startsWith("runs-") && n.endsWith(".jsonl"));
		if (files == null)
		{
			return;
		}
		String current = MONTH.format(ZonedDateTime.now(ZoneOffset.UTC));
		for (File f : files)
		{
			if (f.getName().contains(current))
			{
				continue;
			}
			File gz = new File(f.getParentFile(), f.getName() + ".gz");
			if (gz.exists())
			{
				continue;
			}
			if (gzip(f, gz))
			{
				if (!f.delete())
				{
					log.warn("boss lab compressed {} but could not remove the original", f);
				}
			}
		}
	}

	private boolean gzip(File from, File to)
	{
		File tmp = new File(to.getParentFile(), to.getName() + ".part");
		try (InputStream in = new FileInputStream(from);
			 OutputStream out = new GZIPOutputStream(new FileOutputStream(tmp)))
		{
			byte[] buf = new byte[8192];
			int n;
			while ((n = in.read(buf)) > 0)
			{
				out.write(buf, 0, n);
			}
		}
		catch (IOException e)
		{
			log.warn("boss lab could not compress {}", from, e);
			tmp.delete();
			return false;
		}
		// Only publish the compressed file once it is complete, so an interrupted
		// rotation can never leave a truncated .gz in place of real data.
		if (!tmp.renameTo(to))
		{
			log.warn("boss lab could not finish compressing {}", from);
			tmp.delete();
			return false;
		}
		return true;
	}

	/**
	 * Drop raw per-boundary detail from months older than the limit, keeping the run
	 * summary. Config option "Keep raw events for N months"; 0 keeps everything forever.
	 *
	 * <p>Money totals are computed and written into each record BEFORE its diffs are
	 * dropped, because once they are gone the figures cannot be recomputed. So a pruned
	 * month still reports the right gp, just without the per-item detail behind it.
	 *
	 * <p>Rewrites are atomic: a temporary file is written and then renamed, so an
	 * interrupted prune cannot leave a half-written log in place of real data.
	 *
	 * <p>Called on the background executor.
	 */
	public void prune(int keepMonths)
	{
		if (keepMonths <= 0)
		{
			return;
		}
		YearMonth cutoff = YearMonth.now(ZoneOffset.UTC).minusMonths(keepMonths);
		File[] files = bossDir.listFiles((d, n) -> n.startsWith("runs-"));
		if (files == null)
		{
			return;
		}
		for (File f : files)
		{
			YearMonth month = monthOf(f.getName());
			if (month == null || !month.isBefore(cutoff))
			{
				continue;
			}
			try
			{
				pruneFile(f);
			}
			catch (IOException | RuntimeException e)
			{
				log.warn("boss lab could not prune {}, leaving it alone", f.getName(), e);
			}
		}
	}

	private void pruneFile(File f) throws IOException
	{
		boolean gz = f.getName().endsWith(".gz");
		List<String> out = new ArrayList<>();
		int changed = 0;

		try (BufferedReader r = new BufferedReader(new InputStreamReader(
			gz ? new GZIPInputStream(new FileInputStream(f)) : new FileInputStream(f),
			StandardCharsets.UTF_8)))
		{
			String line;
			while ((line = r.readLine()) != null)
			{
				if (line.trim().isEmpty())
				{
					continue;
				}
				JsonObject run;
				try
				{
					// RuneLite bundles Gson 2.8.5, where JsonParser has no static
					// parseString, so go through the injected Gson instead.
					run = gson.fromJson(line, JsonObject.class);
				}
				catch (RuntimeException e)
				{
					// Keep a line we cannot parse rather than discard a player's data.
					out.add(line);
					continue;
				}
				if (run == null)
				{
					out.add(line);
					continue;
				}
				if (run.has("pruned") && run.get("pruned").getAsBoolean())
				{
					out.add(line);
					continue;
				}
				pruneRun(run);
				out.add(gson.toJson(run));
				changed++;
			}
		}

		if (changed == 0)
		{
			return;
		}

		File tmp = new File(f.getParentFile(), f.getName() + ".part");
		try (Writer w = new java.io.BufferedWriter(new OutputStreamWriter(
			gz ? new GZIPOutputStream(new FileOutputStream(tmp)) : new FileOutputStream(tmp),
			StandardCharsets.UTF_8)))
		{
			for (String line : out)
			{
				w.write(line);
				w.write("\n");
			}
		}
		if (!tmp.renameTo(f))
		{
			// On Windows a rename over an existing file can fail, so retry explicitly.
			if (!f.delete() || !tmp.renameTo(f))
			{
				tmp.delete();
				throw new IOException("could not replace " + f.getName());
			}
		}
		log.debug("boss lab pruned {} run(s) of raw detail from {}", changed, f.getName());
	}

	/** Bake the totals in, then drop the raw detail they were computed from. */
	private void pruneRun(JsonObject run)
	{
		boolean died = run.has("outcome") && "death".equals(run.get("outcome").getAsString());
		long loot = 0;
		long supplies = 0;

		JsonArray boundaries = run.getAsJsonArray("boundaries");
		if (boundaries != null)
		{
			for (JsonElement el : boundaries)
			{
				JsonObject b = el.getAsJsonObject();
				loot += sumStacks(b.getAsJsonArray("loot"), false);
				for (String field : new String[]{"inventory_diff", "equipment_diff", "rune_pouch_diff"})
				{
					supplies += sumStacks(b.getAsJsonArray(field), true);
				}
				// The detail goes; the summary of the boundary stays.
				b.remove("loot");
				b.remove("inventory_diff");
				b.remove("equipment_diff");
				b.remove("rune_pouch_diff");
			}
		}

		long kept = died ? 0 : loot;
		long lost = 0;
		if (died)
		{
			lost = run.has("chest_value_last") && !run.get("chest_value_last").isJsonNull()
				? run.get("chest_value_last").getAsLong() : loot;
		}
		long fee = died && run.has("death_fee") && !run.get("death_fee").isJsonNull()
			? run.get("death_fee").getAsLong() : 0;

		JsonObject totals = new JsonObject();
		totals.addProperty("loot", kept);
		totals.addProperty("loot_lost", lost);
		totals.addProperty("supplies", supplies);
		totals.addProperty("net", kept - supplies - fee);
		run.add("totals", totals);
		run.addProperty("pruned", true);

		run.remove("inventory_start");
		run.remove("equipment_start");
		run.remove("rune_pouch_start");
		run.remove("unknown_events");
	}

	/**
	 * Add up a list of logged stacks.
	 *
	 * @param consumedOnly true to count only the negative quantities, as a positive
	 *                     number: that is what a supply cost is made of
	 */
	private long sumStacks(JsonArray stacks, boolean consumedOnly)
	{
		if (stacks == null)
		{
			return 0;
		}
		long total = 0;
		for (JsonElement el : stacks)
		{
			JsonObject s = el.getAsJsonObject();
			if (!s.has("p") || s.get("p").isJsonNull())
			{
				// An unpriced item contributes nothing rather than a guess.
				continue;
			}
			long qty = s.get("q").getAsLong();
			long price = s.get("p").getAsLong();
			if (consumedOnly)
			{
				if (qty < 0)
				{
					total += -qty * price;
				}
			}
			else
			{
				total += qty * price;
			}
		}
		return total;
	}

	private YearMonth monthOf(String name)
	{
		try
		{
			int i = name.indexOf("runs-") + 5;
			return YearMonth.parse(name.substring(i, i + 7));
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}

	/**
	 * Runs started today, for the side panel.
	 *
	 * <p>Counts lines in the current month's file whose UTC start date is today. Called
	 * on the background executor; the file is small.
	 */
	public int countToday()
	{
		File f = currentFile();
		if (!f.exists())
		{
			return 0;
		}
		String today = DateTimeFormatter.ofPattern("yyyy-MM-dd")
			.format(ZonedDateTime.now(ZoneOffset.UTC));
		String needle = "\"startedAt\":\"" + today;
		try
		{
			return (int) Files.lines(f.toPath(), StandardCharsets.UTF_8)
				.filter(line -> line.contains(needle)).count();
		}
		catch (IOException e)
		{
			return 0;
		}
	}

	/** Runs written into the current month's file, counted by lines. */
	public int countThisMonth()
	{
		File f = currentFile();
		if (!f.exists())
		{
			return 0;
		}
		try
		{
			return (int) Files.lines(f.toPath(), StandardCharsets.UTF_8)
				.filter(s -> !s.trim().isEmpty()).count();
		}
		catch (IOException e)
		{
			return 0;
		}
	}
}
