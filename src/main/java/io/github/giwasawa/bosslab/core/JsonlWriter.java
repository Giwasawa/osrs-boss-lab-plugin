package io.github.giwasawa.bosslab.core;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.Filepath;

/**
 * Appends run records to disk, one JSON object per line.
 *
 * <p>Layout, under the plugin's own data directory:
 * <pre>
 *   &lt;RuneLite dir&gt;/plugin-data/boss-lab/&lt;boss-id&gt;/runs-YYYY-MM.jsonl
 *   &lt;RuneLite dir&gt;/plugin-data/boss-lab/&lt;boss-id&gt;/runs-YYYY-MM.jsonl.gz   (previous months)
 * </pre>
 *
 * <p>All access goes through RuneLite's {@link Filepath}, which cannot reach outside
 * the directory the client hands the plugin. File names are generic and never contain
 * the character name. One file per month; when the month turns over, the previous one
 * is gzipped.
 *
 * <p>Every method here is meant to run on RuneLite's injected background executor,
 * never on the client thread, so the game never stutters on a write.
 */
@Slf4j
public class JsonlWriter
{
	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");

	private final Filepath bossDir;
	private final Gson gson;

	public JsonlWriter(Filepath baseDir, String bossId, Gson gson)
	{
		this.bossDir = baseDir.joinSegment(bossId);
		// Records go out with snake_case field names, which is what
		// data/schema/run-log.schema.json defines and what the Python engine reads.
		// Left to itself Gson would use the Java field names, and nothing downstream
		// could read a single line. Doing it here means no caller can get it wrong.
		// An explicit @SerializedName still wins, so the short item-stack keys stand.
		this.gson = gson.newBuilder()
			.setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
			.create();
	}

	public Filepath directory()
	{
		return bossDir;
	}

	public Filepath currentFile()
	{
		return bossDir.joinSegment("runs-" + MONTH.format(ZonedDateTime.now(ZoneOffset.UTC)) + ".jsonl");
	}

	/**
	 * Append one record. Called on the background executor.
	 *
	 * @return the file written, or null if the write failed
	 */
	public Filepath append(Object record)
	{
		Filepath target = currentFile();
		String line = gson.toJson(record) + "\n";
		try
		{
			bossDir.createDirectories();
			try (Writer w = target.openBufferedWriter(StandardOpenOption.CREATE, StandardOpenOption.APPEND))
			{
				w.write(line);
			}
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("boss lab could not write {}", target, e);
			return null;
		}
		return target;
	}

	/** The run files in this boss's folder. Empty when the folder is not there yet. */
	private List<Filepath> runFiles()
	{
		if (!bossDir.isDirectory())
		{
			return Collections.emptyList();
		}
		try (Stream<Filepath> files = bossDir.walk(1))
		{
			return files
				.filter(f -> f.isFile() && f.getFileName().startsWith("runs-"))
				.collect(Collectors.toList());
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("boss lab could not list {}", bossDir, e);
			return Collections.emptyList();
		}
	}

	/**
	 * Append every logged run, oldest month first, one JSON object per line.
	 *
	 * <p>This is the side panel's "Copy run data": the same lines that are on disk,
	 * compressed months included, gathered so the player never has to find the folder.
	 * Nothing is added to a line and nothing leaves the machine here. Called on the
	 * background executor.
	 *
	 * @return how many runs were appended
	 */
	public int exportTo(StringBuilder out)
	{
		List<Filepath> files = runFiles().stream()
			.filter(f -> f.getFileName().endsWith(".jsonl") || f.getFileName().endsWith(".jsonl.gz"))
			// "runs-2026-10.jsonl.gz" sorts before "runs-2026-11.jsonl": oldest first.
			.sorted((a, b) -> a.getFileName().compareTo(b.getFileName()))
			.collect(Collectors.toList());
		int count = 0;
		for (Filepath f : files)
		{
			boolean gz = f.getFileName().endsWith(".gz");
			try (BufferedReader r = new BufferedReader(new InputStreamReader(
				gz ? new GZIPInputStream(f.openInputStream()) : f.openInputStream(),
				StandardCharsets.UTF_8)))
			{
				String line;
				while ((line = r.readLine()) != null)
				{
					line = line.trim();
					if (!line.isEmpty())
					{
						out.append(line).append('\n');
						count++;
					}
				}
			}
			catch (IOException | RuntimeException e)
			{
				// One unreadable month should not cost the player the others.
				log.warn("boss lab could not read {} for export", f, e);
			}
		}
		return count;
	}

	/**
	 * Gzip any month that is not the current one and is not compressed yet.
	 *
	 * <p>Called on the background executor, at startup and after each write, so a long
	 * session that crosses a month boundary still rotates.
	 */
	public void rotate()
	{
		String current = "runs-" + MONTH.format(ZonedDateTime.now(ZoneOffset.UTC)) + ".jsonl";
		for (Filepath f : runFiles())
		{
			String name = f.getFileName();
			if (!name.endsWith(".jsonl") || name.equals(current))
			{
				continue;
			}
			Filepath gz = bossDir.joinSegment(name + ".gz");
			if (gz.exists())
			{
				continue;
			}
			if (gzip(f, gz))
			{
				try
				{
					f.delete();
				}
				catch (IOException e)
				{
					log.warn("boss lab compressed {} but could not remove the original", f);
				}
			}
		}
	}

	private boolean gzip(Filepath from, Filepath to)
	{
		Filepath tmp = bossDir.joinSegment(to.getFileName() + ".part");
		try
		{
			try (InputStream in = from.openInputStream();
				 OutputStream out = new GZIPOutputStream(tmp.openOutputStream()))
			{
				byte[] buf = new byte[8192];
				int n;
				while ((n = in.read(buf)) > 0)
				{
					out.write(buf, 0, n);
				}
			}
			// Only publish the compressed file once it is complete, so an interrupted
			// rotation can never leave a truncated .gz in place of real data.
			tmp.moveTo(to);
			return true;
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("boss lab could not compress {}", from, e);
			discard(tmp);
			return false;
		}
	}

	private static void discard(Filepath tmp)
	{
		try
		{
			tmp.deleteIfExists();
		}
		catch (IOException | RuntimeException ignored)
		{
			// A leftover .part file is harmless and is overwritten next time.
		}
	}

	/**
	 * Drop raw per-boundary detail from months older than the limit, keeping the run
	 * summary. Config option "Keep raw events for N months"; 0 keeps everything forever.
	 *
	 * <p>Money totals are computed and written into each record BEFORE its diffs are
	 * dropped, because once they are gone the figures cannot be recomputed. So a pruned
	 * month still reports the right gp, just without the per-item detail behind it.
	 *
	 * <p>Rewrites are atomic: a temporary file is written and then moved over the
	 * original, so an interrupted prune cannot leave a half-written log in place of
	 * real data.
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
		for (Filepath f : runFiles())
		{
			String name = f.getFileName();
			if (!name.endsWith(".jsonl") && !name.endsWith(".jsonl.gz"))
			{
				continue;
			}
			YearMonth month = monthOf(name);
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
				log.warn("boss lab could not prune {}, leaving it alone", name, e);
			}
		}
	}

	private void pruneFile(Filepath f) throws IOException
	{
		boolean gz = f.getFileName().endsWith(".gz");
		List<String> out = new ArrayList<>();
		int changed = 0;

		try (BufferedReader r = new BufferedReader(new InputStreamReader(
			gz ? new GZIPInputStream(f.openInputStream()) : f.openInputStream(),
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
				if (run == null || (run.has("pruned") && run.get("pruned").getAsBoolean()))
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

		Filepath tmp = bossDir.joinSegment(f.getFileName() + ".part");
		try
		{
			try (Writer w = new BufferedWriter(new OutputStreamWriter(
				gz ? new GZIPOutputStream(tmp.openOutputStream()) : tmp.openOutputStream(),
				StandardCharsets.UTF_8)))
			{
				for (String line : out)
				{
					w.write(line);
					w.write("\n");
				}
			}
			tmp.moveTo(f, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException | RuntimeException e)
		{
			discard(tmp);
			throw e;
		}
		log.debug("boss lab pruned {} run(s) of raw detail from {}", changed, f.getFileName());
	}

	/** Bake the totals in, then drop the raw detail they were computed from. */
	private void pruneRun(JsonObject run)
	{
		String outcome = run.has("outcome") && !run.get("outcome").isJsonNull()
			? run.get("outcome").getAsString() : "unknown";
		boolean died = "death".equals(outcome);
		// Only a claim banks the loot. A run that ended any other way is not known to
		// have kept anything, so it counts nothing rather than assuming the best.
		boolean claimed = "claim".equals(outcome);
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

		long kept = claimed ? loot : 0;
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

	private static final Pattern STARTED_AT =
		Pattern.compile("\"started_at\":\"(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ)\"");

	/**
	 * Runs started today, for the side panel.
	 *
	 * <p>"Today" is the player's own day, not the UTC one: records carry UTC times, so
	 * the local midnights are converted and the stamps compared as text, which sorts
	 * the same as time in this format. The previous month's file is read too, since a
	 * local day can straddle the UTC month. Called on the background executor.
	 */
	public int countToday()
	{
		return countBetween(
			LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant(),
			LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant());
	}

	int countBetween(Instant from, Instant to)
	{
		DateTimeFormatter stamp =
			DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);
		String lo = stamp.format(from);
		String hi = stamp.format(to);
		int count = 0;
		for (String month : new String[]{MONTH.format(from.atZone(ZoneOffset.UTC)),
			MONTH.format(to.atZone(ZoneOffset.UTC))})
		{
			Filepath f = bossDir.joinSegment("runs-" + month + ".jsonl");
			if (!f.exists())
			{
				continue;
			}
			try (BufferedReader r = f.openBufferedReader())
			{
				count += (int) r.lines().filter(line -> {
					Matcher m = STARTED_AT.matcher(line);
					return m.find() && m.group(1).compareTo(lo) >= 0 && m.group(1).compareTo(hi) < 0;
				}).count();
			}
			catch (IOException | RuntimeException e)
			{
				// A count for a status panel is not worth a stack trace.
			}
			if (lo.substring(0, 7).equals(hi.substring(0, 7)))
			{
				break;
			}
		}
		return count;
	}
}
