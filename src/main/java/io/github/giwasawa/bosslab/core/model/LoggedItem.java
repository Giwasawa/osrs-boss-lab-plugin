package io.github.giwasawa.bosslab.core.model;

import com.google.gson.annotations.SerializedName;

/**
 * A quantity of one item, together with the price that was in force at the moment it
 * was recorded.
 *
 * <p>Section 4.1 of the brief: values never change after they are logged. The engine
 * never re-prices old events, so a run's worth is fixed in the log itself. A price
 * crash or spike only affects events from that moment on.
 *
 * <p>A negative quantity in a diff means the item was consumed. Potions are counted in
 * doses, so a (4) becoming a (3) is a quantity of -1 against the dose unit.
 */
public class LoggedItem
{
	/** How {@link #priceEach} was decided. Lets the dashboard tell a real zero from a gap. */
	public enum PriceSource
	{
		/** RuneLite's own in-memory price table. */
		ITEM_MANAGER("item_manager"),
		/** A crafted_value rule from the boss spec, such as the Mokhaiotl cloth. */
		CRAFTED("crafted"),
		/** ItemComposition reported the item untradeable, so it is worth 0 gp. */
		UNTRADEABLE_ZERO("untradeable_zero"),
		/** Tradeable, but no price was available. priceEach stays null; never guess. */
		MISSING("missing");

		private final String wire;

		PriceSource(String wire)
		{
			this.wire = wire;
		}

		public String wire()
		{
			return wire;
		}
	}

	// Wire names are deliberately short. A run holds dozens of these and section 2.4
	// sets a storage budget of a few KB per run; repeated key names were a third of
	// the file before they were shortened.
	@SerializedName("id")
	public final int itemId;

	@SerializedName("q")
	public final int qty;

	/** Null only when the source is MISSING. Null is not zero. */
	@SerializedName("p")
	public final Integer priceEach;

	/**
	 * Left out entirely when ItemManager supplied the price, which is the common case.
	 * Gson omits a null field, so the rare cases stay explicit and the common one is
	 * free. Readers treat an absent value as ITEM_MANAGER.
	 */
	@SerializedName("src")
	private final String src;

	@SerializedName("n")
	public final Boolean noted;

	/** Not written: the enum is kept for callers, the wire carries {@link #src}. */
	public final transient PriceSource priceSource;

	public LoggedItem(int itemId, int qty, Integer priceEach, PriceSource priceSource, Boolean noted)
	{
		this.itemId = itemId;
		this.qty = qty;
		this.priceEach = priceEach;
		this.priceSource = priceSource;
		this.src = priceSource == PriceSource.ITEM_MANAGER ? null : priceSource.wire();
		this.noted = noted;
	}

	public LoggedItem withQty(int newQty)
	{
		return new LoggedItem(itemId, newQty, priceEach, priceSource, noted);
	}
}
