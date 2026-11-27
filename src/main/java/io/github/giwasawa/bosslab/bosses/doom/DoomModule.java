package io.github.giwasawa.bosslab.bosses.doom;

import io.github.giwasawa.bosslab.core.BossModule;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.RunContext;
import java.util.Collections;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.client.util.Text;

/**
 * Doom of Mokhaiotl.
 *
 * <p>A run is a sequence of delves. The player chooses how deep to push, and a run ends
 * when they claim the loot and leave, die, or go. Delves are recorded with their real
 * number and no cap: a deep delve past 8 keeps its own number and carries the
 * scoreboard's "8+" label alongside it.
 *
 * <p>What each signal means here, and how far it can be trusted:
 * <ul>
 *   <li><b>The boss appears.</b> A delve has begun, and a run if none was open. This is
 *       what lets the first delve's supplies be measured at all.</li>
 *   <li><b>The end-of-delve interface opens</b>, titled "Level N Complete!". Delve N is
 *       cleared, and the interface's loot pile says what the run has earned so far.
 *       RuneLite's own loot tracker reads the same title and the same pile.</li>
 *   <li><b>A "Delve level: N duration" line.</b> Also delve N cleared, with the game's
 *       own timing. Its wording is unconfirmed, so nothing depends on it alone.</li>
 *   <li><b>That interface closes</b> without a claim. The player descended, so the next
 *       delve has begun.</li>
 *   <li><b>The loot-claim script runs.</b> The run ended in a claim. RuneLite's loot
 *       tracker and screenshot plugin key off the same script.</li>
 *   <li><b>The player dies.</b> The run ended in a death, in the delve being fought.</li>
 * </ul>
 * Clears can be announced twice, and a boss can appear when no delve is starting, so
 * every one of these is safe to receive out of order or more than once.
 *
 * <p>The delves are instanced, so there is no fixed region to test. The module latches
 * onto the area at the first of those signals and lets go when the player is seen to
 * have left the instance, or after a long quiet spell.
 *
 * <p>Nothing about the fight is interpreted and nothing is shown.
 */
public class DoomModule implements BossModule
{
	/** Ticks of quiet after which we assume the player has left. 500 ticks is ~5 minutes. */
	private static final int QUIET_TICKS = 500;

	/** Ticks outside any instance before the player is taken to have left the delves. */
	private static final int OUTSIDE_TICKS = 10;

	/**
	 * How long a death waits for a reclaim fee line before the run is written. The fee
	 * can only be attached while the run is still open.
	 */
	private static final int FEE_GRACE_TICKS = 50;

	/** The title of the end-of-delve interface: "Level 2 Complete!". */
	private static final Pattern LEVEL = Pattern.compile("Level\\s+(\\d+)");

	/** A gp figure in the chest's value text, however it is worded or punctuated. */
	private static final Pattern GP = Pattern.compile("([0-9][0-9,\\s]*)");

	/**
	 * A reclaim fee line, should one appear. Not in the spec because it is not specific
	 * to this boss and the wording is unconfirmed; capture mode will show the real text.
	 */
	private static final Pattern FEE = Pattern.compile(
		"(?:reclaim|retrieve)[^0-9]{0,40}([0-9][0-9,]*)\\s*(?:gp|coins)"
			+ "|([0-9][0-9,]*)\\s*(?:gp|coins)[^0-9]{0,40}(?:reclaim|retrieve)",
		Pattern.CASE_INSENSITIVE);

	private boolean inArea;
	private int lastSeenTick;

	/** Game ids, copied out of the spec once so the per-script check is one comparison. */
	private boolean bound;
	private Set<Integer> bossNpcs = Collections.emptySet();
	private Set<Integer> watchedVarps = Collections.emptySet();
	private int chestGroup = -1;
	private int claimScript = -1;

	/** True from the end-of-delve interface opening until it closes. */
	private boolean chestOpen;

	/**
	 * Whether the chest is waiting to be read, and the tick it appeared on.
	 *
	 * <p>A widget is not built when {@code WidgetLoaded} fires, so its children hold no
	 * text or items yet. The read is deferred to the next tick. The flag is separate
	 * from the tick because tick 0 is a real value.
	 */
	private boolean chestPending;
	private int chestLoadedTick;

	/** Tick of a death whose run is still open, waiting on a fee line. -1 when none. */
	private int deathTick = -1;

	/**
	 * Whether the delves were seen to be instanced, learned from where the boss and the
	 * chest actually showed up rather than assumed. Only then does leaving an instance
	 * mean leaving the delves.
	 */
	private boolean arenaIsInstance;
	private int outsideTicks;

	@Override
	public String bossId()
	{
		return "doom-of-mokhaiotl";
	}

	@Override
	public boolean isInArea(WorldPoint point, int[] mapRegions)
	{
		return inArea;
	}

	// ---- recognising the area ----------------------------------------
	@Override
	public boolean probeChat(ChatMessage event)
	{
		// Any of this boss's own lines identifies it. The delve lines are unmistakable.
		String msg = plain(event);
		return msg != null
			&& (msg.startsWith("Delve level") || msg.startsWith("Deep delves completed"));
	}

	@Override
	public boolean probeNpc(int npcId, RunContext ctx)
	{
		bind(ctx.spec());
		return bossNpcs.contains(npcId);
	}

	@Override
	public boolean probeWidget(int groupId, RunContext ctx)
	{
		bind(ctx.spec());
		return groupId == chestGroup;
	}

	private void bind(BossSpec spec)
	{
		if (bound)
		{
			return;
		}
		bound = true;
		BossSpec.Ids ids = spec.ids;
		bossNpcs = BossSpec.Ids.known(ids.npcs);
		watchedVarps = BossSpec.Ids.known(ids.varps);
		Integer group = ids.widget("loot_chest_group");
		chestGroup = group == null ? -1 : group;
		Integer script = ids.script("loot_claim");
		claimScript = script == null ? -1 : script;
	}

	/**
	 * A message with the game's own markup removed.
	 *
	 * <p>Game messages arrive carrying colour and formatting tags, so matching the raw
	 * text would fail against any line the game happens to colour.
	 */
	private static String plain(ChatMessage event)
	{
		String msg = event.getMessage();
		return msg == null ? null : Text.removeTags(msg).trim();
	}

	@Override
	public void onEnterArea(RunContext ctx)
	{
		bind(ctx.spec());
		inArea = true;
		chestOpen = false;
		chestPending = false;
		deathTick = -1;
		arenaIsInstance = false;
		outsideTicks = 0;
		lastSeenTick = ctx.tick();

		// While a boss is being set up, open a run straight away so captured ids have
		// somewhere to go even if no other signal ever matches. That case is exactly
		// what capture mode exists to diagnose.
		if (ctx.capturing() && !ctx.runOpen())
		{
			ctx.startRun();
		}
	}

	@Override
	public void onLeaveArea(RunContext ctx)
	{
		inArea = false;
		chestOpen = false;
		chestPending = false;
		deathTick = -1;
		arenaIsInstance = false;
		outsideTicks = 0;
	}

	// ---- the boss appearing: a delve begins --------------------------
	@Override
	public void onNpcSpawned(int npcId, RunContext ctx)
	{
		if (!bossNpcs.contains(npcId))
		{
			if (ctx.capturing())
			{
				ctx.capture("npc", npcId, null);
			}
			return;
		}
		lastSeenTick = ctx.tick();
		arenaIsInstance = ctx.inInstance();
		outsideTicks = 0;

		if (deathTick >= 0)
		{
			// A new attempt has started, so the fee line is not coming.
			ctx.endRun("death");
			deathTick = -1;
		}
		if (chestOpen)
		{
			// The delve is over and the player has not chosen yet. Not a new delve.
			return;
		}
		if (!ctx.runOpen())
		{
			ctx.startRun();
		}
		// Harmless when a delve is already open: the boss changes form mid-fight.
		ctx.beginBoundary(ctx.lastClosedBoundary() + 1);
	}

	// ---- the end-of-delve interface: a delve is cleared --------------
	@Override
	public void onWidgetLoaded(WidgetLoaded event, RunContext ctx)
	{
		if (event.getGroupId() == chestGroup)
		{
			lastSeenTick = ctx.tick();
			arenaIsInstance = ctx.inInstance();
			outsideTicks = 0;
			chestOpen = true;
			chestPending = true;
			chestLoadedTick = ctx.tick();
			return;
		}
		if (ctx.capturing())
		{
			ctx.capture("widget", event.getGroupId(), null);
		}
	}

	@Override
	public void onWidgetClosed(int groupId, RunContext ctx)
	{
		if (groupId != chestGroup)
		{
			return;
		}
		if (chestPending)
		{
			// Opened and closed within a tick. Read what is still readable.
			chestPending = false;
			readChest(ctx);
		}
		chestOpen = false;
		// A claim ends the run before the interface closes. So if a run is still open
		// here, the player descended, and the next delve starts now.
		if (ctx.runOpen() && deathTick < 0 && ctx.lastClosedBoundary() > 0)
		{
			ctx.beginBoundary(ctx.lastClosedBoundary() + 1);
		}
	}

	/**
	 * Read the chest once it has been built.
	 *
	 * <p>Its title names the delve just cleared. Its pile is the run's loot so far, so
	 * the core records only what this delve added. Its own "Value: X GP" total is kept
	 * too, because a death shows no chest at all and that figure is then the only
	 * statement of what was forfeited.
	 */
	private void readChest(RunContext ctx)
	{
		BossSpec.Ids ids = ctx.spec().ids;

		Integer frame = ids.widget("loot_chest_frame");
		Integer level = frame == null ? null : parseLevel(ctx.widgetChildText(frame, 1));
		int last = ctx.lastClosedBoundary();
		if (level == null)
		{
			// The title could not be read. The delve being fought is the best answer;
			// failing that, the chest is showing the one already closed.
			level = ctx.boundaryOpen() ? ctx.currentBoundary() : last;
			if (ctx.capturing() && frame != null)
			{
				ctx.capture("widget", frame, "title unreadable");
			}
		}
		if (level > 0)
		{
			if (level == last)
			{
				// Already closed, by the chat line or an earlier look at this chest. A
				// delve begun since then was begun too soon.
				ctx.cancelBoundary();
			}
			else
			{
				ctx.closeBoundary(level, ctx.spec().labelFor(level), true);
			}
		}

		readPile(ctx, ids);

		Integer valueId = ids.widget("loot_chest_value");
		if (valueId != null)
		{
			String text = ctx.widgetText(valueId);
			Integer gp = parseGp(text);
			if (gp != null)
			{
				ctx.recordChestValue(gp);
			}
			else if (ctx.capturing())
			{
				// Record the raw text so the parser can be corrected from it.
				ctx.capture("widget", valueId, text);
			}
		}
	}

	/** The loot pile, from whichever source has it. */
	private void readPile(RunContext ctx, BossSpec.Ids ids)
	{
		String source = null;
		for (String key : new String[]{"loot_pile", "loot_pile_during"})
		{
			Integer inventory = ids.inventory(key);
			if (inventory != null && ctx.recordLootPile(inventory) > 0)
			{
				source = key;
				break;
			}
		}
		if (source == null)
		{
			Integer contents = ids.widget("loot_chest_contents");
			if (contents != null && ctx.recordLootFromWidget(contents) > 0)
			{
				source = "loot_chest_contents";
			}
		}
		if (ctx.capturing())
		{
			ctx.capture("widget", chestGroup,
				source == null ? "loot pile empty everywhere" : "loot pile read from " + source);
		}
	}

	static Integer parseLevel(String title)
	{
		if (title == null)
		{
			return null;
		}
		Matcher m = LEVEL.matcher(Text.removeTags(title));
		if (!m.find())
		{
			return null;
		}
		try
		{
			return Integer.parseInt(m.group(1));
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	/**
	 * Pull a gp figure out of the chest's value text.
	 *
	 * <p>The exact wording is unconfirmed, so this takes the first run of digits with
	 * separators stripped rather than assuming a format. Returns null if there is none,
	 * so a wording change records nothing instead of something wrong.
	 */
	static Integer parseGp(String text)
	{
		if (text == null)
		{
			return null;
		}
		Matcher m = GP.matcher(Text.removeTags(text));
		if (!m.find())
		{
			return null;
		}
		try
		{
			long value = Long.parseLong(m.group(1).replaceAll("[,\\s]", ""));
			return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}

	// ---- the claim script: the run ends in a claim -------------------
	@Override
	public void onScript(int scriptId, RunContext ctx)
	{
		if (scriptId != claimScript || !ctx.runOpen() || deathTick >= 0)
		{
			return;
		}
		lastSeenTick = ctx.tick();
		if (chestPending)
		{
			chestPending = false;
			readChest(ctx);
		}
		else
		{
			// One last look, so the claim is the full pile even if a chest was missed.
			Integer pileId = ctx.spec().ids.inventory("loot_pile");
			if (pileId != null)
			{
				ctx.recordLootPile(pileId);
			}
		}
		ctx.endRun("claim");
	}

	// ---- death -------------------------------------------------------
	@Override
	public void onDeath(RunContext ctx)
	{
		if (!ctx.runOpen() || deathTick >= 0)
		{
			return;
		}
		// A death forfeits every drop of the run. There is no chest interface at all:
		// the value goes to zero, less the reclaim fee. Confirmed in game 2026-11-26.
		// So the loss is whatever the last chest showed, which the core carried forward.
		int delve = ctx.boundaryOpen() ? ctx.currentBoundary() : ctx.lastClosedBoundary() + 1;
		ctx.closeBoundary(delve, ctx.spec().labelFor(delve), false);
		// The run stays open a little longer so a fee line can still be attached.
		deathTick = ctx.tick();
		lastSeenTick = ctx.tick();
		chestPending = false;
		chestOpen = false;
	}

	// ---- every tick --------------------------------------------------
	@Override
	public void onTick(RunContext ctx)
	{
		int tick = ctx.tick();
		if (chestPending && tick > chestLoadedTick)
		{
			chestPending = false;
			readChest(ctx);
		}

		if (deathTick >= 0 && tick - deathTick > FEE_GRACE_TICKS)
		{
			ctx.endRun("death");
			deathTick = -1;
		}

		if (ctx.capturing() && ctx.runOpen())
		{
			ctx.captureRegion();
		}

		if (arenaIsInstance && deathTick < 0)
		{
			if (ctx.inInstance())
			{
				outsideTicks = 0;
				lastSeenTick = tick;
			}
			else if (++outsideTicks > OUTSIDE_TICKS)
			{
				// Gone, with neither a claim nor a death: a teleport out.
				leave(ctx);
				return;
			}
		}

		// The fallback, for when nothing said the player left.
		if (inArea && deathTick < 0 && tick - lastSeenTick > QUIET_TICKS)
		{
			leave(ctx);
		}
	}

	private void leave(RunContext ctx)
	{
		if (ctx.runOpen())
		{
			ctx.endRun("unknown");
		}
		onLeaveArea(ctx);
	}

	// ---- chat --------------------------------------------------------
	@Override
	public void onChatMessage(ChatMessage event, RunContext ctx)
	{
		String msg = plain(event);
		if (msg == null || msg.isEmpty())
		{
			return;
		}
		lastSeenTick = ctx.tick();
		BossSpec spec = ctx.spec();

		if (ctx.capturing())
		{
			// Record the exact wording of every game message in the area while setting
			// up, matched or not. A pattern that matches the wrong thing is as much a
			// problem as one that matches nothing, and only the raw text shows which.
			// The raw form is kept, markup and all, since that is what has to be
			// matched against in the end.
			ctx.capture("chat", null, event.getMessage());
		}

		if (deathTick >= 0)
		{
			Matcher fee = FEE.matcher(msg);
			if (fee.find())
			{
				try
				{
					String figure = fee.group(1) != null ? fee.group(1) : fee.group(2);
					ctx.recordDeathFee(Integer.parseInt(figure.replace(",", "")));
				}
				catch (NumberFormatException ignored)
				{
					// Not a number we understand; better to record nothing than a wrong fee.
				}
				ctx.endRun("death");
				deathTick = -1;
			}
			return;
		}

		if (matchDelveComplete(msg, ctx, spec))
		{
			return;
		}
		if (matchRunComplete(msg, ctx, spec))
		{
			return;
		}
		if (matchDeepDelves(msg, ctx, spec))
		{
			return;
		}
		matchPet(msg, ctx, spec);
	}

	/** "Delve level: N duration: m:ss. Personal best: m:ss" */
	private boolean matchDelveComplete(String msg, RunContext ctx, BossSpec spec)
	{
		Matcher m = matcher(spec, "delve_complete", msg);
		if (m == null)
		{
			return false;
		}
		int delve;
		try
		{
			delve = Integer.parseInt(m.group("delve"));
		}
		catch (RuntimeException e)
		{
			return false;
		}
		Double duration = seconds(group(m, "duration"));
		Double pb = seconds(group(m, "pb"));
		// A death never produces this line, so reaching here means the delve was
		// cleared. The chest says the same thing; whichever arrives second is ignored.
		ctx.closeBoundary(delve, spec.labelFor(delve), true);
		if (duration != null)
		{
			ctx.recordPb(delve, duration, pb, pb != null && duration <= pb);
		}
		return true;
	}

	/** "Delve level 1 - 8 duration: m:ss. Personal best: m:ss" */
	private boolean matchRunComplete(String msg, RunContext ctx, BossSpec spec)
	{
		Matcher m = matcher(spec, "run_complete", msg);
		if (m == null)
		{
			return false;
		}
		Double duration = seconds(group(m, "duration"));
		Double pb = seconds(group(m, "pb"));
		if (duration != null && ctx.runOpen())
		{
			ctx.recordPb("1-8", duration, pb, pb != null && duration <= pb);
		}
		// This is a split for the first eight delves, not the end of the run: the player
		// may still be descending. So the run is left open.
		return true;
	}

	private boolean matchDeepDelves(String msg, RunContext ctx, BossSpec spec)
	{
		Matcher m = matcher(spec, "deep_delves", msg);
		if (m == null)
		{
			return false;
		}
		try
		{
			ctx.recordDeepDelves(Integer.parseInt(m.group("count")));
		}
		catch (RuntimeException ignored)
		{
			// Matched but unreadable; nothing to record.
		}
		return true;
	}

	private boolean matchPet(String msg, RunContext ctx, BossSpec spec)
	{
		for (String key : new String[]{"pet", "pet_backpack"})
		{
			if (matcher(spec, key, msg) != null)
			{
				// A unique is recorded the moment it appears, even if the run then dies.
				ctx.recordUnique("pet");
				return true;
			}
		}
		return false;
	}

	// ---- capture mode: values worth checking against a real run ------
	@Override
	public void onVarbitChanged(VarbitChanged event, RunContext ctx)
	{
		if (ctx.capturing() && watchedVarps.contains(event.getVarpId()))
		{
			ctx.capture("varp", event.getVarpId(), Integer.toString(event.getValue()));
		}
	}

	// ---- helpers -----------------------------------------------------
	/** A matcher that found the pattern, or null. */
	private static Matcher matcher(BossSpec spec, String key, String msg)
	{
		BossSpec.ChatPattern p = spec.pattern(key);
		if (p == null || p.compiled() == null)
		{
			return null;
		}
		Matcher m = p.compiled().matcher(msg);
		return m.find() ? m : null;
	}

	private static String group(Matcher m, String name)
	{
		try
		{
			return m.group(name);
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}

	/** "m:ss" or "m:ss.ff" to seconds. Null when absent or unparseable. */
	static Double seconds(String text)
	{
		if (text == null || text.isEmpty())
		{
			return null;
		}
		int colon = text.indexOf(':');
		if (colon < 0)
		{
			return null;
		}
		try
		{
			int minutes = Integer.parseInt(text.substring(0, colon));
			double secs = Double.parseDouble(text.substring(colon + 1));
			return minutes * 60 + secs;
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
