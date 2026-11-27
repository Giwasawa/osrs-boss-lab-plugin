package io.github.giwasawa.bosslab.core;

/**
 * The only surface a boss module may touch.
 *
 * <p>Modules interpret events; they never build records, price items, or write files.
 * Everything here hands work to the core, which queues file writes onto RuneLite's
 * injected background executor. A module therefore cannot stall the client thread even
 * by accident, and cannot reach anything that would breach the data-only rule.
 */
public interface RunContext
{
	/** Begin a run. Takes the full starting snapshot. Ignored if one is already open. */
	void startRun();

	/**
	 * Close the current boundary.
	 *
	 * @param index  boundary number, uncapped: a deep delve keeps its real number
	 * @param label  how the scoreboard names it, for example "8+"
	 * @param cleared true if survived, false if this is where the player died
	 */
	void closeBoundary(int index, String label, boolean cleared);

	/** Record an item the chest showed, priced at this moment. */
	void recordLoot(int itemId, int qty);

	/** Record the interface's own total, kept alongside our computed one for comparison. */
	void recordChestValue(int valueGp);

	/** Record a unique the moment it is rolled, even if the run later ends in a death. */
	void recordUnique(String uniqueKey);

	/** Record a parsed duration and personal best line. */
	void recordPb(Object delve, double durationS, Double pbS, Boolean isNewPb);

	/** Record the "Deep delves completed: N" figure. */
	void recordDeepDelves(int count);

	/** Record a reclaim fee, when the game showed one. */
	void recordDeathFee(int gp);

	/** End the run and queue it for writing. Outcome is claim, death, logout or unknown. */
	void endRun(String outcome);

	/** True when a run is open, so a module can avoid pointless work. */
	boolean runOpen();

	/** The boundary the run is on, or 0 before the first one. */
	int currentBoundary();

	/** Capture mode only: note an id the spec does not map yet. */
	void capture(String kind, Integer id, String detail);

	/** Whether capture mode is on, so a module can skip gathering ids when it is off. */
	boolean capturing();

	/** The loaded spec for this boss, as data. */
	BossSpec spec();

	/** Current game tick, for timing. */
	int tick();

	/**
	 * Read a widget's text, or null when it is absent or empty.
	 *
	 * <p>Modules go through the context rather than holding the client, so the data-only
	 * rules stay enforceable in one place.
	 */
	String widgetText(int componentId);

	/**
	 * Record every item a widget's children hold, priced at this moment.
	 *
	 * @return how many stacks were recorded
	 */
	int recordLootFromWidget(int componentId);
}
