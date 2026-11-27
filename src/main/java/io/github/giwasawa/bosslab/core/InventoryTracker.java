package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.core.model.LoggedItem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;

/**
 * Snapshots of what the player is carrying, and diffs between them.
 *
 * <p>Storage budget, section 2.4: a full snapshot at run start, then a diff at each
 * boundary. That keeps a run near 2-3 KB.
 *
 * <p>Potions are counted in doses, so a (4) becoming a (3) is one dose used, not one
 * item. Doses are read from the trailing "(N)" in the item's own name, so any potion
 * works with no lookup table to maintain.
 *
 * <p>Runs on the client thread only to read containers and varbits, which is cheap.
 * Everything else happens on the background executor.
 */
@Singleton
public class InventoryTracker
{
	/** A potion's dose count lives in its name, for example "Super restore(3)". */
	private static final Pattern DOSE = Pattern.compile("^(.*)\\((\\d)\\)$");

	/** The rune pouch's slots, including the divine pouch's extras. */
	private static final int[] POUCH_TYPE = {
		VarbitID.RUNE_POUCH_TYPE_1, VarbitID.RUNE_POUCH_TYPE_2, VarbitID.RUNE_POUCH_TYPE_3,
		VarbitID.RUNE_POUCH_TYPE_4, VarbitID.RUNE_POUCH_TYPE_5, VarbitID.RUNE_POUCH_TYPE_6,
	};
	private static final int[] POUCH_AMOUNT = {
		VarbitID.RUNE_POUCH_QUANTITY_1, VarbitID.RUNE_POUCH_QUANTITY_2,
		VarbitID.RUNE_POUCH_QUANTITY_3, VarbitID.RUNE_POUCH_QUANTITY_4,
		VarbitID.RUNE_POUCH_QUANTITY_5, VarbitID.RUNE_POUCH_QUANTITY_6,
	};

	private final Client client;
	private final Pricer pricer;

	@Inject
	public InventoryTracker(Client client, Pricer pricer)
	{
		this.client = client;
		this.pricer = pricer;
	}

	/**
	 * What the player holds, keyed so that the same thing in a different form lines up.
	 *
	 * <p>Two kinds of key. A plain item is keyed by its unnoted id, so 20 noted coal and
	 * 20 loose coal are the same row. A potion is keyed by its family name and counted in
	 * doses, so brews in any mix of (4), (3) and (2) add up to one total.
	 */
	public static class Snapshot
	{
		final Map<String, Entry> rows = new LinkedHashMap<>();

		static class Entry
		{
			int qty;            // items, or doses for a potion family
			int representativeId;
			int dosesPerItem;   // 1 for a plain item
			boolean noted;
		}

		boolean isEmpty()
		{
			return rows.isEmpty();
		}
	}

	// ---- reading -----------------------------------------------------
	public Snapshot inventory()
	{
		return fromContainer(client.getItemContainer(InventoryID.INV));
	}

	public Snapshot equipment()
	{
		return fromContainer(client.getItemContainer(InventoryID.WORN));
	}

	private Snapshot fromContainer(ItemContainer container)
	{
		Snapshot snap = new Snapshot();
		if (container == null)
		{
			return snap;
		}
		for (Item item : container.getItems())
		{
			if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
			{
				continue;
			}
			add(snap, item.getId(), item.getQuantity());
		}
		return snap;
	}

	/**
	 * The rune pouch, read from its varbits.
	 *
	 * <p>This is the same data RuneLite's own rune pouch overlay uses, and it covers the
	 * divine pouch's extra slots. The type varbit is an index into a game enum, not an
	 * item id, so it is mapped through {@link EnumID#RUNEPOUCH_RUNE}.
	 */
	public Snapshot runePouch()
	{
		Snapshot snap = new Snapshot();
		EnumComposition runes;
		try
		{
			runes = client.getEnum(EnumID.RUNEPOUCH_RUNE);
		}
		catch (RuntimeException e)
		{
			return snap;
		}
		if (runes == null)
		{
			return snap;
		}
		for (int slot = 0; slot < POUCH_TYPE.length; slot++)
		{
			int type = client.getVarbitValue(POUCH_TYPE[slot]);
			int amount = client.getVarbitValue(POUCH_AMOUNT[slot]);
			if (type <= 0 || amount <= 0)
			{
				continue;
			}
			int itemId;
			try
			{
				itemId = runes.getIntValue(type);
			}
			catch (RuntimeException e)
			{
				continue;
			}
			if (itemId > 0)
			{
				add(snap, itemId, amount);
			}
		}
		return snap;
	}

	private void add(Snapshot snap, int itemId, int qty)
	{
		ItemComposition comp = pricer.composition(itemId);

		boolean noted = false;
		int canonical = itemId;
		if (comp != null && comp.getNote() != -1)
		{
			// A noted stack is the same goods as the loose item, so count them together.
			noted = true;
			int linked = comp.getLinkedNoteId();
			if (linked > 0)
			{
				canonical = linked;
				comp = pricer.composition(canonical);
			}
		}

		String name = comp == null ? null : comp.getName();
		int doses = 1;
		String key = "item:" + canonical;
		if (name != null)
		{
			Matcher m = DOSE.matcher(name);
			if (m.matches())
			{
				doses = Integer.parseInt(m.group(2));
				key = "dose:" + m.group(1).trim();
			}
		}

		Snapshot.Entry e = snap.rows.get(key);
		if (e == null)
		{
			e = new Snapshot.Entry();
			e.representativeId = canonical;
			e.dosesPerItem = doses;
			e.noted = noted;
			snap.rows.put(key, e);
		}
		e.qty += qty * doses;
		// Keep the fullest variant as the one we log, so the price we divide is the
		// price of a full potion rather than a nearly empty one.
		if (doses > e.dosesPerItem)
		{
			e.representativeId = canonical;
			e.dosesPerItem = doses;
		}
	}

	/**
	 * One stack of loot, priced now.
	 *
	 * <p>A noted stack is logged against the loose item, which is the one that carries a
	 * price. Loot is counted in items, never doses: it is what the chest showed.
	 */
	public LoggedItem lootItem(BossSpec spec, int itemId, int qty)
	{
		ItemComposition comp = pricer.composition(itemId);
		boolean noted = false;
		int canonical = itemId;
		if (comp != null && comp.getNote() != -1)
		{
			noted = true;
			int linked = comp.getLinkedNoteId();
			if (linked > 0)
			{
				canonical = linked;
			}
		}
		return pricer.price(spec, canonical, qty, noted);
	}

	// ---- pricing a snapshot or a diff --------------------------------
	public List<LoggedItem> toLogged(BossSpec spec, Snapshot snap)
	{
		List<LoggedItem> out = new ArrayList<>();
		for (Snapshot.Entry e : snap.rows.values())
		{
			if (e.qty != 0)
			{
				out.add(logged(spec, e, e.qty));
			}
		}
		return out;
	}

	/**
	 * What changed between two snapshots.
	 *
	 * <p>Negative quantities are consumption, which is what a supply cost is made of.
	 * Positive ones are things that arrived, usually loot, already counted at the chest.
	 */
	public List<LoggedItem> diff(BossSpec spec, Snapshot before, Snapshot after)
	{
		List<LoggedItem> out = new ArrayList<>();
		Map<String, Snapshot.Entry> seen = new LinkedHashMap<>(after.rows);
		for (Map.Entry<String, Snapshot.Entry> row : before.rows.entrySet())
		{
			Snapshot.Entry was = row.getValue();
			Snapshot.Entry now = seen.remove(row.getKey());
			int delta = (now == null ? 0 : now.qty) - was.qty;
			if (delta != 0)
			{
				out.add(logged(spec, now != null ? now : was, delta));
			}
		}
		for (Snapshot.Entry gained : seen.values())
		{
			if (gained.qty != 0)
			{
				out.add(logged(spec, gained, gained.qty));
			}
		}
		return out;
	}

	private LoggedItem logged(BossSpec spec, Snapshot.Entry e, int qty)
	{
		LoggedItem priced = pricer.price(spec, e.representativeId, qty, e.noted);
		if (e.dosesPerItem > 1 && priced.priceEach != null)
		{
			// qty is in doses, so the price must be per dose.
			int perDose = priced.priceEach / e.dosesPerItem;
			return new LoggedItem(priced.itemId, qty, perDose, priced.priceSource,
				priced.noted);
		}
		return priced;
	}
}
