package io.github.giwasawa.bosslab.core;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import lombok.extern.slf4j.Slf4j;

/**
 * A boss spec, as data.
 *
 * <p>Generated from {@code bosses/<id>/spec.yaml} by {@code tools/build_plugin_spec.py}
 * and bundled as a JSON resource, so the YAML stays the single source of truth and the
 * plugin needs no YAML dependency. RuneLite already provides Gson.
 *
 * <p>Nothing here is hard-coded in Java. A null game id means "not known yet", so the
 * plugin falls back to its other signals and degrades rather than breaking.
 */
@Slf4j
public class BossSpec
{
	public String id;
	public String name;
	public String version;

	@SerializedName("boundary_unit")
	public String boundaryUnit = "boundary";

	@SerializedName("rate_cap_at")
	public int rateCapAt = Integer.MAX_VALUE;

	@SerializedName("scoreboard_cap_label")
	public String scoreboardCapLabel;

	public List<Unique> uniques = new ArrayList<>();

	@SerializedName("untradeable_item_ids")
	public List<Integer> untradeableItemIds = new ArrayList<>();

	@SerializedName("untradeable_names")
	public List<String> untradeableNames = new ArrayList<>();

	@SerializedName("crafted_value")
	public List<CraftedValue> craftedValue = new ArrayList<>();

	@SerializedName("chat_patterns")
	public List<ChatPattern> chatPatterns = new ArrayList<>();

	public Ids ids = new Ids();

	private transient Set<Integer> untradeableSet;
	private transient Set<String> untradeableNameSet;

	public static class Unique
	{
		public String key;
		public String name;
		@SerializedName("item_id")
		public Integer itemId;
		@SerializedName("min_boundary")
		public Integer minBoundary;
		@SerializedName("is_pet")
		public boolean isPet;
	}

	/** An item whose worth is not its own price, such as the Mokhaiotl cloth. */
	public static class CraftedValue
	{
		public String key;
		@SerializedName("item_id")
		public int itemId;
		@SerializedName("output_item_id")
		public int outputItemId;
		public List<Part> subtract = new ArrayList<>();
		@SerializedName("ge_tax_rate")
		public double geTaxRate;
		@SerializedName("ge_tax_cap")
		public long geTaxCap;

		public static class Part
		{
			@SerializedName("item_id")
			public int itemId;
			public int qty;
		}
	}

	public static class ChatPattern
	{
		public String key;
		public String pattern;
		public boolean verified;
		private transient Pattern compiled;

		/** Null when the pattern does not compile, which is logged once and skipped. */
		public Pattern compiled()
		{
			if (compiled == null && pattern != null)
			{
				try
				{
					compiled = Pattern.compile(pattern);
				}
				catch (PatternSyntaxException e)
				{
					log.warn("boss spec chat pattern {} does not compile, skipping it", key, e);
					pattern = null;
				}
			}
			return compiled;
		}
	}

	/** Game ids. Everything is optional; null means capture mode has not mapped it yet. */
	public static class Ids
	{
		public List<Integer> regions = new ArrayList<>();
		public java.util.Map<String, Integer> widgets = Collections.emptyMap();
		public java.util.Map<String, Integer> varbits = Collections.emptyMap();
		public java.util.Map<String, Integer> objects = Collections.emptyMap();
		public java.util.Map<String, Integer> npcs = Collections.emptyMap();
		public java.util.Map<String, Integer> scripts = Collections.emptyMap();
		public java.util.Map<String, Integer> inventories = Collections.emptyMap();
		public java.util.Map<String, Integer> varps = Collections.emptyMap();

		public Integer widget(String key)
		{
			return widgets == null ? null : widgets.get(key);
		}

		public Integer varbit(String key)
		{
			return varbits == null ? null : varbits.get(key);
		}

		public Integer script(String key)
		{
			return scripts == null ? null : scripts.get(key);
		}

		public Integer inventory(String key)
		{
			return inventories == null ? null : inventories.get(key);
		}

		/** Every mapped id in a group, with the unmapped (null) ones left out. */
		public static Set<Integer> known(java.util.Map<String, Integer> group)
		{
			Set<Integer> out = new HashSet<>();
			if (group != null)
			{
				for (Integer id : group.values())
				{
					if (id != null)
					{
						out.add(id);
					}
				}
			}
			return out;
		}
	}

	// ---- loading ----------------------------------------------------
	public static BossSpec load(Gson gson, String bossId) throws IOException
	{
		// Relative to this class's own package, so it resolves the same whether the
		// plugin runs from classes on disk or from a packaged jar.
		String resource = "specs/" + bossId + ".json";
		try (InputStream in = BossSpec.class.getResourceAsStream(resource))
		{
			if (in == null)
			{
				throw new IOException("no bundled spec resource " + resource
					+ "; run tools/build_plugin_spec.py");
			}
			BossSpec spec = gson.fromJson(
				new InputStreamReader(in, StandardCharsets.UTF_8), BossSpec.class);
			if (spec == null || spec.id == null)
			{
				throw new IOException("spec resource " + resource + " is empty or malformed");
			}
			return spec;
		}
	}

	// ---- queries ----------------------------------------------------
	public ChatPattern pattern(String key)
	{
		for (ChatPattern p : chatPatterns)
		{
			if (key.equals(p.key))
			{
				return p;
			}
		}
		return null;
	}

	public CraftedValue crafted(int itemId)
	{
		for (CraftedValue c : craftedValue)
		{
			if (c.itemId == itemId)
			{
				return c;
			}
		}
		return null;
	}

	/** Documented expectation only. The plugin still asks ItemComposition at runtime. */
	public boolean expectedUntradeable(int itemId)
	{
		if (untradeableSet == null)
		{
			untradeableSet = new HashSet<>(untradeableItemIds);
		}
		return untradeableSet.contains(itemId);
	}

	public boolean expectedUntradeableName(String name)
	{
		if (untradeableNameSet == null)
		{
			untradeableNameSet = new HashSet<>(untradeableNames);
		}
		return name != null && untradeableNameSet.contains(name);
	}

	/** The label the scoreboard uses for a boundary, so "8+" rides along with delve 11. */
	public String labelFor(int boundary)
	{
		if (scoreboardCapLabel != null && boundary >= rateCapAt)
		{
			return scoreboardCapLabel;
		}
		return Integer.toString(boundary);
	}

	public String uniqueKeyForItem(int itemId)
	{
		for (Unique u : uniques)
		{
			if (u.itemId != null && u.itemId == itemId)
			{
				return u.key;
			}
		}
		return null;
	}
}
