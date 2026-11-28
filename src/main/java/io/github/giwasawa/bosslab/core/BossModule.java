package io.github.giwasawa.bosslab.core;

import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;

/**
 * Everything boss-specific lives behind this interface.
 *
 * <p>Nothing in {@code core/} names a particular boss. A module decides where the boss
 * is and what its events mean; the core owns the session, the snapshots, pricing, the
 * writer and the panel. Adding a boss means adding a module here plus a spec under
 * {@code bosses/<id>/}, an engine adapter and a dashboard tab.
 *
 * <p>Implementations must be cheap. Handlers run on the client thread, so they should
 * copy small values and hand everything else to the {@link RunContext}.
 */
public interface BossModule
{
	/** Boss id, matching the folder name under bosses/. */
	String bossId();

	/** True when this point is inside the boss area. Nothing is recorded outside it. */
	boolean isInArea(WorldPoint point, int[] mapRegions);

	/**
	 * Does this message identify this boss's area?
	 *
	 * <p>Needed because a boss can be instanced, so its region id is not fixed and
	 * {@link #isInArea} cannot recognise it from coordinates alone. The plugin offers
	 * every game message to every module while no module is active; a module that
	 * recognises its own boss latches on and {@link #isInArea} starts returning true.
	 *
	 * <p>Only messages from the game itself are offered here, never another player's.
	 */
	default boolean probeChat(ChatMessage event)
	{
		return false;
	}

	/**
	 * Does this NPC appearing identify this boss's area? Offered while no module is
	 * active, like {@link #probeChat}.
	 */
	default boolean probeNpc(int npcId, RunContext ctx)
	{
		return false;
	}

	/** Does this interface opening identify this boss's area? */
	default boolean probeWidget(int groupId, RunContext ctx)
	{
		return false;
	}

	/** Called when the player enters the area, before any run starts. */
	default void onEnterArea(RunContext ctx)
	{
	}

	/** Called when the player leaves the area. A run still open here ends as a logout. */
	default void onLeaveArea(RunContext ctx)
	{
	}

	default void onChatMessage(ChatMessage event, RunContext ctx)
	{
	}

	default void onWidgetLoaded(WidgetLoaded event, RunContext ctx)
	{
	}

	default void onWidgetClosed(int groupId, RunContext ctx)
	{
	}

	default void onVarbitChanged(VarbitChanged event, RunContext ctx)
	{
	}

	/** An NPC appeared near the player. Only its id is passed, nothing else about it. */
	default void onNpcSpawned(int npcId, RunContext ctx)
	{
	}

	/**
	 * A game script is about to run. Called for every script while in the area, which
	 * is a great many, so an implementation must be a single integer comparison.
	 */
	default void onScript(int scriptId, RunContext ctx)
	{
	}

	/**
	 * An item container the game keeps was updated. Only the container's id and its
	 * items are passed on, for a module to recognise a loot pile of its own.
	 */
	default void onItemContainer(int containerId, net.runelite.api.Item[] items, RunContext ctx)
	{
	}

	/** Once per tick while in the area. Keep this almost empty. */
	default void onTick(RunContext ctx)
	{
	}

	/** The local player died. The module decides what that means for the run. */
	default void onDeath(RunContext ctx)
	{
	}
}
