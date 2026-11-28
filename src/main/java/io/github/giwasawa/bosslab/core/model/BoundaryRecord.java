package io.github.giwasawa.bosslab.core.model;

import java.util.ArrayList;
import java.util.List;

/**
 * One boundary of a run. For Doom that is one delve.
 *
 * <p>Boundaries are not capped: a deep delve past 8 is recorded with its real number,
 * and carries the scoreboard's own "8+" label alongside it.
 */
public class BoundaryRecord
{
	/** Not final: a run joined part-way learns a boundary's real number only when it closes. */
	public int index;
	public String label;
	/** "cleared" or "died". */
	public String result = "cleared";

	public Integer startTick;
	public Integer endTick;
	public String startedAt;
	public String endedAt;
	public Double durationS;

	/**
	 * From this boundary's chest appearing to the next one starting: looting, restoring,
	 * positioning. Null on the last boundary of a run, which has no idle time.
	 */
	public Double idleS;

	public final List<LoggedItem> loot = new ArrayList<>();
	public Integer chestValueGp;
	/**
	 * True when the player moved on without opening this boundary's chest, so its loot
	 * is in a later boundary's list. Absent otherwise.
	 */
	public Boolean chestNotRead;

	public final List<LoggedItem> inventoryDiff = new ArrayList<>();
	public final List<LoggedItem> equipmentDiff = new ArrayList<>();
	public final List<LoggedItem> runePouchDiff = new ArrayList<>();

	public Integer damageTaken = 0;
	public Integer prayerUsed = 0;

	/** Unique keys rolled here. Recorded the moment one appears, even if the run then dies. */
	public final List<String> uniques = new ArrayList<>();

	public BoundaryRecord(int index)
	{
		this.index = index;
		this.label = Integer.toString(index);
	}
}
