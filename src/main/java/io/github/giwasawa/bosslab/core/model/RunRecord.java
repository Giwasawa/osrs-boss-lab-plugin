package io.github.giwasawa.bosslab.core.model;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;

/**
 * One run of one boss: the unit the plugin writes, one JSON object per line.
 *
 * <p>Carries no personal data of any kind. No character name, no account hash or id, no
 * other players, no chat from other players, no location outside the boss area. The run
 * id is random and derived from nothing about the account.
 */
public class RunRecord
{
	public static final String SCHEMA_VERSION = "1.0.0";

	public String schemaVersion = SCHEMA_VERSION;
	public String pluginVersion;
	public String boss;
	public String specVersion;
	public String referenceVersion;

	public String runId;
	public String startedAt;
	public String endedAt;
	public Integer startTick;
	public Integer endTick;

	/** "claim", "death", "logout" or "unknown". */
	public String outcome = "unknown";
	public int depthReached;
	public Integer deathFee;

	/**
	 * The last value the loot chest showed before the run ended.
	 *
	 * <p>A death shows no chest interface at all: the value simply goes to zero, less the
	 * reclaim fee. So on a death this field is what was forfeited, carried forward from
	 * the last chest the player did see.
	 */
	public Integer chestValueLast;

	public final List<BoundaryRecord> boundaries = new ArrayList<>();

	public final List<LoggedItem> inventoryStart = new ArrayList<>();
	public final List<LoggedItem> equipmentStart = new ArrayList<>();
	public final List<LoggedItem> runePouchStart = new ArrayList<>();

	public final List<PbLine> pbLines = new ArrayList<>();
	public Integer deepDelvesCompleted;

	public final List<UnknownEvent> unknownEvents = new ArrayList<>();

	/**
	 * Money totals, written only when a month is pruned.
	 *
	 * <p>Once the per-boundary diffs are dropped the figures cannot be recomputed, so
	 * they are fixed here first. Absent on a full record.
	 */
	public Totals totals;

	/** True when raw per-boundary detail was dropped by the keep-raw-months option. */
	public Boolean pruned;

	public static class Totals
	{
		public long loot;
		@SerializedName("loot_lost")
		public long lootLost;
		public long supplies;
		public long net;
	}

	/** A parsed duration and personal best line, rather than the raw text. */
	public static class PbLine
	{
		public Object delve;
		public double durationS;
		public Double pbS;
		public Boolean isNewPb;
	}

	/**
	 * Capture mode only: an id seen inside the boss area that the spec does not yet map.
	 * The player plays a few runs, then the ids go into spec.yaml. Nothing is hard-coded.
	 */
	public static class UnknownEvent
	{
		public String kind;
		public int tick;
		public Integer id;
		public String detail;

		public UnknownEvent(String kind, int tick, Integer id, String detail)
		{
			this.kind = kind;
			this.tick = tick;
			this.id = id;
			this.detail = detail;
		}
	}
}
