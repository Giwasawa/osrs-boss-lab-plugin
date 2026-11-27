package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.core.model.BoundaryRecord;
import io.github.giwasawa.bosslab.core.model.LoggedItem;
import io.github.giwasawa.bosslab.core.model.RunRecord;
import java.io.File;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.widgets.Widget;

/**
 * Owns the run lifecycle and implements the only API a boss module may call.
 *
 * <p>Division of labour: a module says "this boundary just closed"; this class decides
 * what that means for the record, takes the snapshots, prices the items and hands the
 * finished record to the writer on the background executor. A module never writes a
 * file and never touches a price.
 *
 * <p>The run id is a random UUID fragment. It is derived from nothing about the account,
 * and no character name, account hash, or other player ever enters a record.
 */
@Slf4j
public class RunRecorder implements RunContext
{
	private static final DateTimeFormatter UTC =
		DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

	private final Client client;
	private final InventoryTracker tracker;
	private final BossSpec spec;
	private final JsonlWriter writer;
	private final ScheduledExecutorService executor;
	private final String pluginVersion;
	private final Consumer<File> onWritten;

	private RunRecord run;
	private BoundaryRecord boundary;
	private InventoryTracker.Snapshot invAtBoundary;
	private InventoryTracker.Snapshot equipAtBoundary;
	private InventoryTracker.Snapshot pouchAtBoundary;

	/** Set when a boundary closes; the gap until the next one starts is idle time. */
	private Long idleStartedMs;
	private long boundaryStartedMs;
	private int boundaryStartTick;

	private boolean captureMode;
	private int keepMonths;

	public RunRecorder(Client client, InventoryTracker tracker, BossSpec spec,
					   JsonlWriter writer, ScheduledExecutorService executor,
					   String pluginVersion, Consumer<File> onWritten)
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

	// ---- RunContext --------------------------------------------------
	@Override
	public void startRun()
	{
		if (run != null)
		{
			return;
		}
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
		boundaryStartTick = run.startTick;
		idleStartedMs = null;
		log.debug("boss lab: run {} started", run.runId);
	}

	@Override
	public void closeBoundary(int index, String label, boolean cleared)
	{
		if (run == null)
		{
			// A boundary without a run means we joined mid-run. Open one so the rest
			// of the run is still recorded, rather than dropping it on the floor.
			startRun();
		}
		BoundaryRecord b = boundary != null && boundary.index == index
			? boundary : new BoundaryRecord(index);
		b.label = label != null ? label : spec.labelFor(index);
		b.result = cleared ? "cleared" : "died";
		b.startTick = boundaryStartTick;
		b.endTick = client.getTickCount();
		b.startedAt = iso(boundaryStartedMs);
		b.endedAt = now();
		if (b.durationS == null)
		{
			b.durationS = round((System.currentTimeMillis() - boundaryStartedMs) / 1000.0);
		}

		InventoryTracker.Snapshot inv = tracker.inventory();
		InventoryTracker.Snapshot equip = tracker.equipment();
		InventoryTracker.Snapshot pouch = tracker.runePouch();
		b.inventoryDiff.addAll(tracker.diff(spec, invAtBoundary, inv));
		b.equipmentDiff.addAll(tracker.diff(spec, equipAtBoundary, equip));
		b.runePouchDiff.addAll(tracker.diff(spec, pouchAtBoundary, pouch));
		invAtBoundary = inv;
		equipAtBoundary = equip;
		pouchAtBoundary = pouch;

		if (boundary == null || boundary.index != index)
		{
			run.boundaries.add(b);
		}
		run.depthReached = Math.max(run.depthReached, index);
		boundary = null;

		// The chest is up now, so idle time starts. It ends when the next delve does.
		idleStartedMs = System.currentTimeMillis();
		boundaryStartedMs = idleStartedMs;
		boundaryStartTick = b.endTick;
	}

	/** Called when the next boundary begins, to close off the idle gap. */
	public void beginBoundary(int index)
	{
		long nowMs = System.currentTimeMillis();
		if (idleStartedMs != null && !run().boundaries.isEmpty())
		{
			BoundaryRecord prev = run.boundaries.get(run.boundaries.size() - 1);
			prev.idleS = round((nowMs - idleStartedMs) / 1000.0);
			idleStartedMs = null;
		}
		boundary = new BoundaryRecord(index);
		boundary.label = spec.labelFor(index);
		boundaryStartedMs = nowMs;
		boundaryStartTick = client.getTickCount();
	}

	@Override
	public void recordLoot(int itemId, int qty)
	{
		BoundaryRecord target = currentOrLast();
		if (target == null)
		{
			return;
		}
		target.loot.add(pricerFor(itemId, qty));
	}

	@Override
	public void recordChestValue(int valueGp)
	{
		BoundaryRecord target = currentOrLast();
		if (target != null)
		{
			target.chestValueGp = valueGp;
		}
		if (run != null)
		{
			// Carried forward so a death, which shows no chest at all, still knows what
			// was forfeited.
			run.chestValueLast = valueGp;
		}
	}

	@Override
	public void recordUnique(String uniqueKey)
	{
		BoundaryRecord target = currentOrLast();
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
			if (boundary != null && boundary.index == (Integer) delve)
			{
				boundary.durationS = durationS;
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
	public void endRun(String outcome)
	{
		if (run == null)
		{
			return;
		}
		RunRecord finished = run;
		finished.outcome = outcome;
		finished.endedAt = now();
		finished.endTick = client.getTickCount();
		if (finished.boundaries.isEmpty() && finished.unknownEvents.isEmpty())
		{
			// Nothing happened, so there is nothing worth a line in the log. A record
			// with captured events but no boundaries IS worth keeping: that is what a
			// capture-mode session looks like when the chat patterns did not match,
			// and it carries the raw text needed to fix them.
			reset();
			return;
		}
		// The last boundary of a run has no idle time, by definition.
		if (!finished.boundaries.isEmpty())
		{
			finished.boundaries.get(finished.boundaries.size() - 1).idleS = null;
		}
		if (!"death".equals(outcome))
		{
			finished.deathFee = null;
			finished.chestValueLast = null;
		}
		reset();

		final int keep = keepMonths;
		executor.execute(() -> {
			File written = writer.append(finished);
			writer.rotate();
			writer.prune(keep);
			if (written != null && onWritten != null)
			{
				onWritten.accept(written);
			}
		});
		log.debug("boss lab: run queued, outcome {}, depth {}", outcome, finished.depthReached);
	}

	@Override
	public boolean runOpen()
	{
		return run != null;
	}

	@Override
	public int currentBoundary()
	{
		if (boundary != null)
		{
			return boundary.index;
		}
		return run == null ? 0 : run.depthReached;
	}

	@Override
	public void capture(String kind, Integer id, String detail)
	{
		if (!captureMode || run == null)
		{
			return;
		}
		if (run.unknownEvents.size() >= 400)
		{
			// A cap, so a mis-set capture mode cannot grow a log without bound.
			return;
		}
		run.unknownEvents.add(new RunRecord.UnknownEvent(kind, client.getTickCount(), id, detail));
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
	public String widgetText(int componentId)
	{
		Widget w = client.getWidget(componentId);
		if (w == null || w.isHidden())
		{
			return null;
		}
		String text = w.getText();
		return text == null || text.isEmpty() ? null : text;
	}

	@Override
	public int recordLootFromWidget(int componentId)
	{
		Widget w = client.getWidget(componentId);
		if (w == null)
		{
			return 0;
		}
		BoundaryRecord target = currentOrLast();
		if (target == null)
		{
			return 0;
		}
		// The chest is authoritative for this boundary's loot, so replace anything
		// inferred from the inventory diff rather than adding to it.
		target.loot.clear();
		int found = 0;
		found += readInto(target, w.getDynamicChildren());
		if (found == 0)
		{
			found += readInto(target, w.getChildren());
		}
		return found;
	}

	private int readInto(BoundaryRecord target, Widget[] children)
	{
		if (children == null)
		{
			return 0;
		}
		int found = 0;
		for (Widget child : children)
		{
			if (child == null)
			{
				continue;
			}
			int itemId = child.getItemId();
			int qty = child.getItemQuantity();
			if (itemId <= 0 || qty <= 0)
			{
				continue;
			}
			target.loot.add(pricerFor(itemId, qty));
			found++;
		}
		return found;
	}

	// ---- damage and prayer, fed by the plugin's event handlers --------
	public void addDamageTaken(int amount)
	{
		BoundaryRecord target = currentOrLast();
		if (target != null)
		{
			target.damageTaken = (target.damageTaken == null ? 0 : target.damageTaken) + amount;
		}
	}

	public void addPrayerUsed(int points)
	{
		BoundaryRecord target = currentOrLast();
		if (target != null)
		{
			target.prayerUsed = (target.prayerUsed == null ? 0 : target.prayerUsed) + points;
		}
	}

	// ---- helpers -----------------------------------------------------
	private RunRecord run()
	{
		return run;
	}

	private BoundaryRecord currentOrLast()
	{
		if (boundary != null)
		{
			return boundary;
		}
		if (run != null && !run.boundaries.isEmpty())
		{
			return run.boundaries.get(run.boundaries.size() - 1);
		}
		return null;
	}

	private LoggedItem pricerFor(int itemId, int qty)
	{
		return tracker.toLogged(spec, singleton(itemId, qty)).get(0);
	}

	private InventoryTracker.Snapshot singleton(int itemId, int qty)
	{
		InventoryTracker.Snapshot s = new InventoryTracker.Snapshot();
		InventoryTracker.Snapshot.Entry e = new InventoryTracker.Snapshot.Entry();
		e.qty = qty;
		e.representativeId = itemId;
		e.dosesPerItem = 1;
		s.rows.put("item:" + itemId, e);
		return s;
	}

	private void reset()
	{
		run = null;
		boundary = null;
		idleStartedMs = null;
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

	/** For the side panel: how many runs are in this month's file. */
	public List<String> status()
	{
		List<String> out = new ArrayList<>();
		out.add(run == null ? "idle" : "recording run " + run.runId);
		return out;
	}
}
