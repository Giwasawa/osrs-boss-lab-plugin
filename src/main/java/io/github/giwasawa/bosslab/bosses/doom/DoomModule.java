package io.github.giwasawa.bosslab.bosses.doom;

import io.github.giwasawa.bosslab.core.BossModule;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.RunContext;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.client.util.Text;

/**
 * Doom of Mokhaiotl.
 *
 * <p>A run is a sequence of delves. The player chooses how deep to push, and a run ends
 * when they claim the loot and leave, die, or log out. Delves are recorded with their
 * real number and no cap: a deep delve past 8 keeps its own number and carries the
 * scoreboard's "8+" label alongside it.
 *
 * <p>Area detection is by chat, not by region. The delves are instanced, so the region
 * id is not fixed. A delve completion line is unambiguous, so the module latches on when
 * it sees one and lets go after a quiet spell. Capture mode records the region ids seen,
 * so they can be added to the spec later as a faster check.
 *
 * <p>Nothing about the fight is interpreted and nothing is shown. The module only turns
 * game messages into record boundaries.
 */
@Slf4j
public class DoomModule implements BossModule
{
	/** Ticks of quiet after which we assume the player has left. 500 ticks is ~5 minutes. */
	private static final int QUIET_TICKS = 500;

	/**
	 * A reclaim fee line, should one appear. Not in the spec because it is not specific
	 * to this boss and the wording is unconfirmed; capture mode will show the real text.
	 */
	/** A gp figure in the chest's value text, however it is worded or punctuated. */
	private static final Pattern GP = Pattern.compile("([0-9][0-9,\\s]*)");

	private static final Pattern FEE = Pattern.compile(
		"(?:reclaim|retrieve)[^0-9]{0,40}([0-9][0-9,]*)\\s*(?:gp|coins)", Pattern.CASE_INSENSITIVE);

	private boolean inArea;
	private int lastSeenTick;
	private int currentDelve;
	private boolean deathPending;

	/**
	 * Whether the loot chest is waiting to be read, and the tick it appeared on.
	 *
	 * <p>A widget is not built when {@code WidgetLoaded} fires, so its children hold no
	 * items yet. The read is deferred to the next tick, which is the usual way round
	 * this and costs nothing.
	 *
	 * <p>The flag is separate from the tick deliberately. Using 0 as a "nothing pending"
	 * sentinel would collide with tick 0, which is a real value.
	 */
	private boolean chestPending;
	private int chestLoadedTick;

	@Override
	public String bossId()
	{
		return "doom-of-mokhaiotl";
	}

	@Override
	public boolean isInArea(WorldPoint point, int[] mapRegions)
	{
		if (!inArea)
		{
			return false;
		}
		return true;
	}

	@Override
	public boolean probeChat(ChatMessage event)
	{
		// Any of this boss's own lines identifies it. The delve lines are unmistakable.
		String msg = plain(event);
		return msg != null
			&& (msg.startsWith("Delve level") || msg.startsWith("Deep delves completed"));
	}

	/**
	 * A message with the game's own markup removed.
	 *
	 * <p>Game messages arrive carrying colour and formatting tags, so matching the raw
	 * text would fail against any line the game happens to colour. The chat patterns are
	 * written against the words, so the tags come off first.
	 */
	private static String plain(ChatMessage event)
	{
		String msg = event.getMessage();
		return msg == null ? null : Text.removeTags(msg).trim();
	}

	@Override
	public void onEnterArea(RunContext ctx)
	{
		inArea = true;
		currentDelve = 0;
		deathPending = false;
		lastSeenTick = ctx.tick();

		// While a boss is being set up, open a run straight away so captured ids have
		// somewhere to go. Without this, capture mode could record nothing at all: a
		// run normally opens only once a delve line matches, and an unverified pattern
		// that fails to match is exactly what capture mode exists to diagnose.
		if (ctx.capturing() && !ctx.runOpen())
		{
			ctx.startRun();
		}
	}

	@Override
	public void onLeaveArea(RunContext ctx)
	{
		inArea = false;
		currentDelve = 0;
		deathPending = false;
		chestPending = false;
	}

	@Override
	public void onTick(RunContext ctx)
	{
		if (chestPending && ctx.tick() > chestLoadedTick)
		{
			chestPending = false;
			readChest(ctx);
		}

		// Let go after a long quiet spell, so a run cannot stay open forever if the
		// player teleports out without any closing message.
		if (inArea && ctx.tick() - lastSeenTick > QUIET_TICKS)
		{
			if (ctx.runOpen())
			{
				ctx.endRun("unknown");
			}
			inArea = false;
			currentDelve = 0;
		}
		if (ctx.capturing() && ctx.runOpen())
		{
			// Recorded once per run so the region ids can go into the spec later.
			ctx.capture("object", null, null);
		}
	}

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
		if (matchPet(msg, ctx, spec))
		{
			return;
		}

		Matcher fee = FEE.matcher(msg);
		if (deathPending && fee.find())
		{
			try
			{
				ctx.recordDeathFee(Integer.parseInt(fee.group(1).replace(",", "")));
			}
			catch (NumberFormatException ignored)
			{
				// Not a number we understand; better to record nothing than a wrong fee.
			}
			return;
		}

	}

	/** "Delve level: N duration: m:ss. Personal best: m:ss" */
	private boolean matchDelveComplete(String msg, RunContext ctx, BossSpec spec)
	{
		BossSpec.ChatPattern p = spec.pattern("delve_complete");
		if (p == null || p.compiled() == null)
		{
			return false;
		}
		Matcher m = p.compiled().matcher(msg);
		if (!m.find())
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

		if (!ctx.runOpen())
		{
			ctx.startRun();
		}
		Double duration = seconds(group(m, "duration"));
		Double pb = seconds(group(m, "pb"));
		// The delve is over, so close it. A death never produces this line, so reaching
		// here means it was cleared.
		ctx.closeBoundary(delve, spec.labelFor(delve), true);
		if (duration != null)
		{
			ctx.recordPb(delve, duration, pb, pb != null && duration <= pb);
		}
		currentDelve = delve;
		return true;
	}

	/** "Delve level 1 - 8 duration: m:ss. Personal best: m:ss" */
	private boolean matchRunComplete(String msg, RunContext ctx, BossSpec spec)
	{
		BossSpec.ChatPattern p = spec.pattern("run_complete");
		if (p == null || p.compiled() == null)
		{
			return false;
		}
		Matcher m = p.compiled().matcher(msg);
		if (!m.find())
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
		BossSpec.ChatPattern p = spec.pattern("deep_delves");
		if (p == null || p.compiled() == null)
		{
			return false;
		}
		Matcher m = p.compiled().matcher(msg);
		if (!m.find())
		{
			return false;
		}
		try
		{
			ctx.recordDeepDelves(Integer.parseInt(m.group("count")));
		}
		catch (RuntimeException ignored)
		{
			return true;
		}
		return true;
	}

	private boolean matchPet(String msg, RunContext ctx, BossSpec spec)
	{
		for (String key : new String[]{"pet", "pet_backpack"})
		{
			BossSpec.ChatPattern p = spec.pattern(key);
			if (p != null && p.compiled() != null && p.compiled().matcher(msg).find())
			{
				// A unique is recorded the moment it appears, even if the run then dies.
				ctx.recordUnique("pet");
				return true;
			}
		}
		return false;
	}

	@Override
	public void onWidgetLoaded(WidgetLoaded event, RunContext ctx)
	{
		Integer chestGroup = ctx.spec().ids.widget("loot_chest_group");
		if (chestGroup != null && event.getGroupId() == chestGroup)
		{
			// The chest is up, so this delve's loot is now knowable. Reading it has to
			// wait a tick for the interface to be built.
			lastSeenTick = ctx.tick();
			chestPending = true;
			chestLoadedTick = ctx.tick();
			return;
		}
		if (ctx.capturing())
		{
			ctx.capture("widget", event.getGroupId(), null);
		}
	}

	/**
	 * Read the chest once it has been built.
	 *
	 * <p>The chest is the authoritative record of what a delve paid out, so it replaces
	 * the figure otherwise inferred from the inventory diff. Its own "Value: X GP" total
	 * is kept alongside ours so the two can be compared, and because a death shows no
	 * chest at all, the running total is what tells us later what a death forfeited.
	 */
	private void readChest(RunContext ctx)
	{
		BossSpec.Ids ids = ctx.spec().ids;
		Integer contents = ids.widget("loot_chest_contents");
		Integer valueId = ids.widget("loot_chest_value");

		if (contents != null)
		{
			int found = ctx.recordLootFromWidget(contents);
			if (found == 0 && ctx.capturing())
			{
				ctx.capture("widget", contents, "loot contents held no items");
			}
		}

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

		if (ctx.capturing())
		{
			for (String key : new String[]{"loot_chest_earned_header", "loot_chest_claim_header"})
			{
				Integer id = ids.widget(key);
				if (id != null)
				{
					ctx.capture("widget", id, ctx.widgetText(id));
				}
			}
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
		Matcher m = GP.matcher(text);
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

	@Override
	public void onVarbitChanged(VarbitChanged event, RunContext ctx)
	{
		Integer delveVarbit = ctx.spec().ids.varbit("delve_level");
		if (delveVarbit != null && event.getVarbitId() == delveVarbit)
		{
			int value = event.getValue();
			if (value > 0 && value != currentDelve)
			{
				currentDelve = value;
				lastSeenTick = ctx.tick();
			}
		}
	}

	@Override
	public void onDeath(RunContext ctx)
	{
		if (!ctx.runOpen())
		{
			return;
		}
		// A death forfeits every drop of the run. There is no chest interface at all:
		// the value goes to zero, less the reclaim fee. Confirmed in game
		// 2026-11-26. So the loss is whatever the last chest showed, which the core
		// already carried forward.
		int delve = currentDelve > 0 ? currentDelve : ctx.currentBoundary();
		deathPending = true;
		ctx.closeBoundary(Math.max(delve, 1), ctx.spec().labelFor(Math.max(delve, 1)), false);
		ctx.endRun("death");
		currentDelve = 0;
		// A death opens no chest, so any pending read is moot.
		chestPending = false;
	}

	// ---- helpers -----------------------------------------------------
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
