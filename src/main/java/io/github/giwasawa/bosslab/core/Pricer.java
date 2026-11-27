package io.github.giwasawa.bosslab.core;

import io.github.giwasawa.bosslab.core.model.LoggedItem;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ItemComposition;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemManager;

/**
 * Prices an item at the moment it is recorded.
 *
 * <p>Prices come from {@link ItemManager#getItemPrice}, a local lookup in the price
 * table RuneLite downloads and refreshes by itself, whether or not this plugin is
 * installed. So this plugin adds zero network requests, to the wiki or anyone else, no
 * matter how many players use it. This must never be replaced with direct calls to the
 * wiki prices API.
 *
 * <p>Order of checks, from section 4.1 of the brief:
 * <ol>
 *   <li>a {@code crafted_value} rule in the spec, with each part priced now</li>
 *   <li>otherwise, is the item untradeable per {@link ItemComposition#isTradeable()}
 *       (not "its price is 0")? Then 0 gp</li>
 *   <li>otherwise the current price; and if a tradeable item has no price, record null
 *       and flag it rather than guess</li>
 * </ol>
 */
@Singleton
public class Pricer
{
	private final ItemManager itemManager;

	@Inject
	public Pricer(ItemManager itemManager)
	{
		this.itemManager = itemManager;
	}

	/**
	 * Build a logged stack, deciding the price now so it is fixed in the log for good.
	 *
	 * @param canonicalId the unnoted id, which is what carries a price
	 * @param noted       whether the stack was held in noted form
	 */
	public LoggedItem price(BossSpec spec, int canonicalId, int qty, boolean noted)
	{
		BossSpec.CraftedValue rule = spec.crafted(canonicalId);
		if (rule != null)
		{
			Integer v = craftedValue(rule);
			if (v != null)
			{
				return new LoggedItem(canonicalId, qty, v,
					LoggedItem.PriceSource.CRAFTED, noted ? Boolean.TRUE : null);
			}
			// Fall through rather than report 0: a crafted item valued at 0 would be wrong.
		}

		if (canonicalId == ItemID.COINS || canonicalId == ItemID.PLATINUM)
		{
			// Currency cannot be traded on the Grand Exchange, so the tradeability test
			// below would call it worthless. ItemManager prices it at face value.
			return new LoggedItem(canonicalId, qty, (int) safePrice(canonicalId),
				LoggedItem.PriceSource.ITEM_MANAGER, noted ? Boolean.TRUE : null);
		}

		if (isUntradeable(spec, canonicalId))
		{
			return new LoggedItem(canonicalId, qty, 0,
				LoggedItem.PriceSource.UNTRADEABLE_ZERO, noted ? Boolean.TRUE : null);
		}

		long price = safePrice(canonicalId);
		if (price <= 0)
		{
			// Tradeable but unpriced. Null is not zero, and we do not guess.
			return new LoggedItem(canonicalId, qty, null,
				LoggedItem.PriceSource.MISSING, noted ? Boolean.TRUE : null);
		}
		return new LoggedItem(canonicalId, qty, (int) Math.min(price, Integer.MAX_VALUE),
			LoggedItem.PriceSource.ITEM_MANAGER, noted ? Boolean.TRUE : null);
	}

	/**
	 * Worth of an item whose price is not its own.
	 *
	 * <p>For Doom this is the Mokhaiotl cloth: the confliction gauntlets it becomes,
	 * less the tormented bracelet and the 10,000 demon tears consumed, less GE tax.
	 * Returns null if any part has no price, so the caller can decide rather than guess.
	 */
	Integer craftedValue(BossSpec.CraftedValue rule)
	{
		long output = safePrice(rule.outputItemId);
		if (output <= 0)
		{
			return null;
		}
		long total = output;
		for (BossSpec.CraftedValue.Part p : rule.subtract)
		{
			long each = safePrice(p.itemId);
			if (each <= 0)
			{
				return null;
			}
			total -= each * (long) p.qty;
		}
		if (rule.geTaxRate > 0)
		{
			long tax = (long) (output * rule.geTaxRate);
			if (rule.geTaxCap > 0)
			{
				tax = Math.min(tax, rule.geTaxCap);
			}
			total -= tax;
		}
		if (total <= 0)
		{
			return null;
		}
		return (int) Math.min(total, Integer.MAX_VALUE);
	}

	/**
	 * The brief is explicit: test tradeability, not "price is 0". A tradeable item can
	 * legitimately have no price, and that is a gap to flag rather than a zero.
	 */
	private boolean isUntradeable(BossSpec spec, int itemId)
	{
		ItemComposition comp = composition(itemId);
		if (comp != null)
		{
			if (!comp.isTradeable())
			{
				return true;
			}
			// Some items are matched by name because their id varies per instance,
			// such as an elite clue scroll.
			return spec.expectedUntradeableName(comp.getName());
		}
		// No composition available, so fall back to the spec's documented list.
		return spec.expectedUntradeable(itemId);
	}

	private long safePrice(int itemId)
	{
		try
		{
			return itemManager.getItemPrice(itemId);
		}
		catch (RuntimeException e)
		{
			return 0;
		}
	}

	ItemComposition composition(int itemId)
	{
		try
		{
			return itemManager.getItemComposition(itemId);
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}
}
