package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.core.model.BoundaryRecord;
import io.github.giwasawa.bosslab.core.model.LoggedItem;
import io.github.giwasawa.bosslab.core.model.RunRecord;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.widgets.Widget;
import net.runelite.client.util.Filepath;

/**
 * Owns the run lifecycle and implements the only API a boss module may call.
 *
 * <p>Division of labour: a module says "this boundary just began" or "just closed"; this
 * class decides what that means for the record, takes the snapshots, prices the items
 * and hands the finished record to the writer on the background executor. A module never
 * writes a file and never touches a price.
 *
 * <p>A run is a sequence of boundaries. At any moment either one boundary is open, being
 * fought, or none is and the player is between boundaries. Damage and prayer go to the
 * open boundary; loot goes to the last one that closed, because that is the one the
 * loot was earned in.
 *
 * <p>The run id is a random UUID fragment. It is derived from nothing about the account,
 * and no character name, account hash, or other player ever enters a record.
 */
@Slf4j
public class RunRecorder implements RunContext
{
	private static final DateTimeFormatter UTC =
		DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

	/** A cap, so a mis-set capture mode cannot grow a log without bound. */
	private static final int MAX_CAPTURED = 400;

	private final Client client;
	private final InventoryTracker tracker;
	private final BossSpec spec;
	private final JsonlWriter writer;
	private final ScheduledExecutorService executor;
	private final String pluginVersion;
	private final Consumer<Filepath> onWritten;

	private RunRecord run;
	/** The boundary being fought, or null between boundaries. */
	private BoundaryRecord open;
	/** True once a boundary has closed as a death. The run can then only end as one. */
	private boolean died;
	/** Whether the chest has been read since the last boundary closed. */
	private boolean chestRead;

	private InventoryTracker.Snapshot invAtBoundary;
	private InventoryTracker.Snapshot equipAtBoundary;
	private InventoryTracker.Snapshot pouchAtBoundary;

	private long boundaryStartedMs;
	private int boundaryStartTick;
	/** When the last boundary closed. Idle time runs from here to the next begin. */
	private long lastClosedMs;

	/** The loot pile as last read, item id to quantity, so only additions are recorded. */
	private Map<Integer, Integer> pile = new HashMap<>();

	/** Capture mode: ids already noted in this run, so each is written once. */
	private final Set<String> captured = new HashSet<>();

	private boolean captureMode;
	private int keepMonths;

	public RunRecorder(Client client, InventoryTracker tracker, BossSpec spec,
					   JsonlWriter writer, ScheduledExecutorService executor,
					   String pluginVersion, Consumer<Filepath> onWritten)
	{
		this.client = client;
		this.tracker = tracker;
		this.spec = spec;
		this.writer = writer;
		this.executor = executor;
		this.pluginVersion = pluginVersion;
		this.onWritten = onWritten;
	}

	public void setCaptureMode(boolean on)
	{
		this.captureMode = on;
	}

	public void setKeepMonths(int months)
	{
		this.keepMonths = months;
	}

	// ---- RunContext: lifecycle ---------------------------------------
	@Override
	public void startRun()
	{
		if (run != null)
		{
			return;
		}
		reset();
		run = new RunRecord();
		run.pluginVersion = pluginVersion;
		run.boss = spec.id;
		run.specVersion = spec.version;
		run.runId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
		run.startedAt = now();
		run.startTick = client.getTickCount();

		invAtBoundary = tracker.inventory();
		equipAtBoundary = tracker.equipment();
		pouchAtBoundary = tracker.runePouch();
		run.inventoryStart.addAll(tracker.toLogged(spec, invAtBoundary));
		run.equipmentStart.addAll(tracker.toLogged(spec, equipAtBoundary));
		run.runePouchStart.addAll(tracker.toLogged(spec, pouchAtBoundary));

		boundaryStartedMs = System.currentTimeMillis();
		lastClosedMs = boundaryStartedMs;
		boundaryStartTick = run.startTick;
		log.debug("boss lab: run {} started", run.runId);
	}

	@Override
	public void beginBoundary(int index)
	{
		if (run == null)
		{
			startRun();
		}
		if (died || open != null)
		{
			return;
		}
		long nowMs = System.currentTimeMillis();
		BoundaryRecord prev = lastClosed();
		if (prev != null)
		{
			prev.idleS = round((nowMs - lastClosedMs) / 1000.0);
			markChestUnread(prev);
		}
		open = new BoundaryRecord(index);
		open.label = spec.labelFor(index);
		boundaryStartedMs = nowMs;
		boundaryStartTick = client.getTickCount();
	}

	@Override
	public void cancelBoundary()
	{
		if (open == null)
		{
			return;
		}
		BoundaryRecord prev = lastClosed();
		if (prev != null)
		{
			prev.damageTaken += open.damageTaken;
			prev.prayerUsed += open.prayerUsed;
			for (String u : open.uniques)
			{
				if (!prev.uniques.contains(u))
				{
					prev.uniques.add(u);
				}
			}
			// The gap never ended, so whatever was measured for it is void.
			prev.idleS = null;
			prev.chestNotRead = null;
			boundaryStartedMs = lastClosedMs;
			if (prev.endTick != null)
			{
				boundaryStartTick = prev.endTick;
			}
		}
		open = null;
	}

	@Override
	public void closeBoundary(int index, String label, boolean cleared)
	{
		if (died)
		{
			return;
		}
		BoundaryRecord prev = lastClosed();
		if (run != null && prev != null && cleared && prev.index == index)
		{
			// The same clear, announced a second way.
			return;
		}
		if (run != null && prev != null && !cleared && index <= prev.index)
		{
			// A death is always in the boundary after the last one cleared.
			index = prev.index + 1;
		}
		else if (run != null && prev != null && index < prev.index)
		{
			// Boundary numbers only go up within a run. One going down means a new run
			// began without the old one being seen to end, so end it here.
			endRun("unknown");
		}
		if (run == null)
		{
			// A boundary without a run means we joined part-way. Open one so the rest of
			// the run is still recorded, rather than dropping it on the floor.
			startRun();
		}

		finish(index, label, cleared ? "cleared" : "died");
		died = !cleared;
	}

	/**
	 * Flag a cleared boundary whose chest was never looked at.
	 *
	 * <p>The game only sends the pile while the chest is open. A player who descends
	 * without opening it leaves nothing to read, so that boundary's loot turns up in
	 * the next reading, on a later boundary. The run's total is still right; the
	 * split is not, and this says so rather than letting it read as "no loot".
	 */
	private void markChestUnread(BoundaryRecord b)
	{
		if (b != null && "cleared".equals(b.result) && !chestRead)
		{
			b.chestNotRead = true;
		}
	}

	/** Put the boundary being fought, or a fresh one, into the record with a result. */
	private void finish(int index, String label, String result)
	{
		BoundaryRecord b = open != null ? open : new BoundaryRecord(index);
		b.index = index;
		b.label = label != null ? label : spec.labelFor(index);
		b.result = result;
		b.startTick = boundaryStartTick;
		b.endTick = client.getTickCount();
		b.startedAt = iso(boundaryStartedMs);
		b.endedAt = now();
		long nowMs = System.currentTimeMillis();
		if (b.durationS == null)
		{
			b.durationS = round((nowMs - boundaryStartedMs) / 1000.0);
		}

		InventoryTracker.Snapshot inv = tracker.inventory();
		InventoryTracker.Snapshot equip = tracker.equipment();
		InventoryTracker.Snapshot pouch = tracker.runePouch();
		b.inventoryDiff.addAll(tracker.diff(spec, invAtBoundary, inv));
		b.equipmentDiff.addAll(tracker.diff(spec, equipAtBoundary, equip));
		b.runePouchDiff.addAll(tracker.diff(spec, pouchAtBoundary, pouch));
		// Wielding or unwielding moves an item between the two, which is neither a
		// loss nor a gain. Left in, a weapon swap would read as that weapon consumed.
		cancelMoves(b.inventoryDiff, b.equipmentDiff);
		invAtBoundary = inv;
		equipAtBoundary = equip;
		pouchAtBoundary = pouch;

		run.boundaries.add(b);
		chestRead = false;
		run.depthReached = Math.max(run.depthReached, index);
		open = null;

		lastClosedMs = nowMs;
		boundaryStartedMs = nowMs;
		boundaryStartTick = b.endTick;
	}

	@Override
	public void endRun(String outcome)
	{
		if (run == null)
		{
			return;
		}
		if (open != null && !died)
		{
			// Still being fought when the run ended: the player teleported out or
			// logged off. It was neither cleared nor died in, but the time and
			// supplies spent in it were real, so it is recorded as what it was.
			finish(open.index, open.label, "left");
		}
		markChestUnread(lastClosed());
		RunRecord finished = run;
		finished.outcome = died ? "death" : outcome;
		finished.endedAt = now();
		finished.endTick = client.getTickCount();
		reset();

		if (finished.boundaries.isEmpty() && finished.unknownEvents.isEmpty())
		{
			// Nothing happened, so there is nothing worth a line in the log. A record
			// with captured events but no boundaries IS worth keeping: that is what a
			// capture-mode session looks like when no signal matched, and it carries
			// the raw text needed to fix them.
			return;
		}
		// The last boundary of a run has no idle time, by definition.
		if (!finished.boundaries.isEmpty())
		{
			finished.boundaries.get(finished.boundaries.size() - 1).idleS = null;
		}
		if (!"death".equals(finished.outcome))
		{
			finished.deathFee = null;
		}
		if ("claim".equals(finished.outcome))
		{
			// Only meaningful when the loot was not banked.
			finished.chestValueLast = null;
		}

		final int keep = keepMonths;
		executor.execute(() -> {
			Filepath written = writer.append(finished);
			writer.rotate();
			writer.prune(keep);
			if (written != null && onWritten != null)
			{
				onWritten.accept(written);
			}
		});
		log.debug("boss lab: run queued, outcome {}, depth {}", finished.outcome, finished.depthReached);
	}

	@Override
	public boolean runOpen()
	{
		return run != null;
	}

	@Override
	public boolean boundaryOpen()
	{
		return open != null;
	}

	@Override
	public int currentBoundary()
	{
		return open != null ? open.index : lastClosedBoundary();
	}

	@Override
	public int lastClosedBoundary()
	{
		BoundaryRecord prev = lastClosed();
		return prev == null ? 0 : prev.index;
	}

	// ---- RunContext: what a boundary earned --------------------------
	@Override
	public void recordChestValue(int valueGp)
	{
		if (run == null)
		{
			return;
		}
		BoundaryRecord target = lastClosed();
		if (target != null)
		{
			target.chestValueGp = valueGp;
			chestRead = true;
		}
		// Carried forward so a death, which shows no chest at all, still knows what
		// was forfeited.
		run.chestValueLast = valueGp;
	}

	@Override
	public void recordUnique(String uniqueKey)
	{
		BoundaryRecord target = openOrLast();
		if (target != null && !target.uniques.contains(uniqueKey))
		{
			target.uniques.add(uniqueKey);
		}
	}

	@Override
	public void recordPb(Object delve, double durationS, Double pbS, Boolean isNewPb)
	{
		if (run == null)
		{
			return;
		}
		RunRecord.PbLine line = new RunRecord.PbLine();
		line.delve = delve;
		line.durationS = durationS;
		line.pbS = pbS;
		line.isNewPb = isNewPb;
		run.pbLines.add(line);

		// The chat line is the game's own timing, so prefer it over our wall clock.
		if (delve instanceof Integer)
		{
			for (BoundaryRecord b : run.boundaries)
			{
				if (b.index == (Integer) delve)
				{
					b.durationS = durationS;
				}
			}
			if (open != null && open.index == (Integer) delve)
			{
				open.durationS = durationS;
			}
		}
	}

	@Override
	public void recordDeepDelves(int count)
	{
		if (run != null)
		{
			run.deepDelvesCompleted = count;
		}
	}

	@Override
	public void recordDeathFee(int gp)
	{
		if (run != null)
		{
			run.deathFee = gp;
		}
	}

	@Override
	public int recordLootPile(int inventoryId)
	{
		ItemContainer container = client.getItemContainer(inventoryId);
		if (container == null)
		{
			return -1;
		}
		return recordLootPile(container.getItems());
	}

	@Override
	public int recordLootPile(Item[] items)
	{
		Map<Integer, Integer> now = new LinkedHashMap<>();
		if (items != null)
		{
			for (Item item : items)
			{
				if (item != null && item.getId() > 0 && item.getQuantity() > 0)
				{
					now.merge(item.getId(), item.getQuantity(), Integer::sum);
				}
			}
		}
		return applyPile(now);
	}

	/**
	 * Record what the pile gained since it was last read.
	 *
	 * <p>The pile accumulates across a run, so a boundary's own loot is the difference
	 * between two readings. Each addition is priced now, which is the moment the chest
	 * showed it. Each item is compared with the most it has ever been seen at, so a
	 * reading that comes up short, as one taken while the interface is closing can,
	 * neither records a loss nor makes the next full reading count everything twice.
	 */
	private int applyPile(Map<Integer, Integer> now)
	{
		BoundaryRecord target = lastClosed();
		if (run == null || target == null || now.isEmpty())
		{
			return now.size();
		}
		chestRead = true;
		for (Map.Entry<Integer, Integer> e : now.entrySet())
		{
			int gained = e.getValue() - pile.getOrDefault(e.getKey(), 0);
			if (gained <= 0)
			{
				continue;
			}
			pile.put(e.getKey(), e.getValue());
			target.loot.add(tracker.lootItem(spec, e.getKey(), gained));
			// A unique is recorded the moment it shows, even if the run then dies.
			String unique = spec.uniqueKeyForItem(e.getKey());
			if (unique != null && !target.uniques.contains(unique))
			{
				target.uniques.add(unique);
			}
		}
		return now.size();
	}

	// ---- RunContext: reading the game --------------------------------
	@Override
	public void capture(String kind, Integer id, String detail)
	{
		if (!captureMode || run == null || run.unknownEvents.size() >= MAX_CAPTURED)
		{
			return;
		}
		// Chat is kept line by line, since the order and repetition are the point.
		// Everything else is an id, and seeing it once is all there is to learn.
		if (!"chat".equals(kind) && !captured.add(kind + ":" + id + ":" + detail))
		{
			return;
		}
		run.unknownEvents.add(new RunRecord.UnknownEvent(kind, client.getTickCount(), id, detail));
	}

	@Override
	public void captureRegion()
	{
		if (!captureMode || run == null)
		{
			return;
		}
		Player local = client.getLocalPlayer();
		LocalPoint at = local == null ? null : local.getLocalLocation();
		if (at == null)
		{
			return;
		}
		// In an instance the live coordinates are arbitrary; the template they were
		// copied from is the stable part, and it is still only the boss area.
		WorldPoint template = WorldPoint.fromLocalInstance(client, at);
		if (template != null)
		{
			capture("region", template.getRegionID(), inInstance() ? "instance" : null);
		}
	}

	@Override
	public boolean capturing()
	{
		return captureMode;
	}

	@Override
	public BossSpec spec()
	{
		return spec;
	}

	@Override
	public int tick()
	{
		return client.getTickCount();
	}

	@Override
	public boolean inInstance()
	{
		WorldView view = client.getTopLevelWorldView();
		return view != null && view.isInstance();
	}

	@Override
	public String widgetText(int componentId)
	{
		return text(client.getWidget(componentId));
	}

	@Override
	public String widgetChildText(int componentId, int child)
	{
		Widget w = client.getWidget(componentId);
		return w == null ? null : text(w.getChild(child));
	}

	private static String text(Widget w)
	{
		if (w == null || w.isHidden())
		{
			return null;
		}
		String text = w.getText();
		return text == null || text.isEmpty() ? null : text;
	}

	// ---- damage and prayer, fed by the plugin's event handlers --------
	public void addDamageTaken(int amount)
	{
		BoundaryRecord target = openOrLast();
		if (target != null)
		{
			target.damageTaken += amount;
		}
	}

	public void addPrayerUsed(int points)
	{
		BoundaryRecord target = openOrLast();
		if (target != null)
		{
			target.prayerUsed += points;
		}
	}

	// ---- helpers -----------------------------------------------------
	/** Remove what left one list and arrived in the other, item for item. */
	static void cancelMoves(java.util.List<LoggedItem> one, java.util.List<LoggedItem> other)
	{
		for (int i = one.size() - 1; i >= 0; i--)
		{
			LoggedItem a = one.get(i);
			for (int j = other.size() - 1; j >= 0; j--)
			{
				LoggedItem b = other.get(j);
				if (a.itemId != b.itemId || a.qty == 0 || Integer.signum(a.qty) == Integer.signum(b.qty))
				{
					continue;
				}
				int moved = Math.min(Math.abs(a.qty), Math.abs(b.qty));
				a = a.withQty(a.qty - Integer.signum(a.qty) * moved);
				b = b.withQty(b.qty - Integer.signum(b.qty) * moved);
				if (b.qty == 0)
				{
					other.remove(j);
				}
				else
				{
					other.set(j, b);
				}
			}
			if (a.qty == 0)
			{
				one.remove(i);
			}
			else
			{
				one.set(i, a);
			}
		}
	}

	private BoundaryRecord lastClosed()
	{
		if (run == null || run.boundaries.isEmpty())
		{
			return null;
		}
		return run.boundaries.get(run.boundaries.size() - 1);
	}

	private BoundaryRecord openOrLast()
	{
		return open != null ? open : lastClosed();
	}

	private void reset()
	{
		run = null;
		open = null;
		died = false;
		chestRead = false;
		pile = new HashMap<>();
		captured.clear();
	}

	private static String now()
	{
		return UTC.format(Instant.now());
	}

	private static String iso(long ms)
	{
		return UTC.format(Instant.ofEpochMilli(ms));
	}

	private static double round(double v)
	{
		return Math.round(v * 10.0) / 10.0;
	}
}
