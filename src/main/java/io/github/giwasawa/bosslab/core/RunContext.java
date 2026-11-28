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
	 * A boundary has started: the player is now fighting it.
	 *
	 * <p>Closes the idle gap after the previous boundary. Ignored if one is already
	 * open, so a repeated signal is harmless. Starts a run if none is open.
	 */
	void beginBoundary(int index);

	/**
	 * Take back a {@link #beginBoundary} that turned out to be premature.
	 *
	 * <p>Whatever was counted against it is folded into the previous boundary, and the
	 * idle gap is treated as never having ended.
	 */
	void cancelBoundary();

	/**
	 * Close a boundary.
	 *
	 * <p>Safe to call twice for the same cleared boundary: a boss can announce a clear
	 * through more than one signal, and the second is ignored.
	 *
	 * @param index  boundary number, uncapped: a deep delve keeps its real number
	 * @param label  how the scoreboard names it, for example "8+"
	 * @param cleared true if survived, false if this is where the player died
	 */
	void closeBoundary(int index, String label, boolean cleared);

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

	/**
	 * End the run and queue it for writing. Outcome is claim, death, logout or unknown.
	 *
	 * <p>A run in which a boundary closed as a death always ends as a death, whatever
	 * is passed here, so a logout straight after dying cannot relabel it.
	 */
	void endRun(String outcome);

	/** True when a run is open, so a module can avoid pointless work. */
	boolean runOpen();

	/** True while a boundary is being fought, false between boundaries. */
	boolean boundaryOpen();

	/** The boundary being fought, else the last one closed, else 0. */
	int currentBoundary();

	/** The last boundary that closed in this run, or 0 if none has. */
	int lastClosedBoundary();

	/** Capture mode only: note an id the spec does not map yet. */
	void capture(String kind, Integer id, String detail);

	/** Capture mode only: note the map region the player is in, inside the boss area. */
	void captureRegion();

	/** Whether capture mode is on, so a module can skip gathering ids when it is off. */
	boolean capturing();

	/** The loaded spec for this boss, as data. */
	BossSpec spec();

	/** Current game tick, for timing. */
	int tick();

	/** Whether the player is in an instanced area right now. */
	boolean inInstance();

	/**
	 * Read a widget's text, or null when it is absent or empty.
	 *
	 * <p>Modules go through the context rather than holding the client, so the data-only
	 * rules stay enforceable in one place.
	 */
	String widgetText(int componentId);

	/** Read the text of one static child of a widget, or null. */
	String widgetChildText(int componentId, int child);

	/**
	 * Record the loot a run has accumulated so far, from an item container.
	 *
	 * <p>The container is a running pile, so only what was added since the last reading
	 * is recorded, against the last boundary that closed and priced at this moment.
	 * Reading the same pile twice records nothing the second time.
	 *
	 * @return how many stacks the pile holds, or -1 when the container is not there
	 */
	int recordLootPile(int inventoryId);

	/** As {@link #recordLootPile(int)}, from items the game has just delivered. */
	int recordLootPile(net.runelite.api.Item[] items);

}
