package io.github.giwasawa.bosslab.core;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup(BossLabConfig.GROUP)
public interface BossLabConfig extends Config
{
	String GROUP = "bosslab";

	@ConfigSection(
		name = "Logging",
		description = "What gets written to disk",
		position = 0
	)
	String loggingSection = "logging";

	@ConfigSection(
		name = "Setting up a boss",
		description = "Only needed once per boss, to map its game ids",
		position = 10,
		closedByDefault = true
	)
	String setupSection = "setup";

	@ConfigItem(
		keyName = "loggingEnabled",
		name = "Record runs",
		description = "Write a line to a local file for each boss run. Nothing is sent anywhere.",
		section = loggingSection,
		position = 1
	)
	default boolean loggingEnabled()
	{
		return true;
	}

	@ConfigItem(
		keyName = "keepRawMonths",
		name = "Keep raw events for",
		description = "Months of per-delve detail to keep. 0 keeps everything forever. "
			+ "Older months keep their run summaries either way.",
		section = loggingSection,
		position = 2
	)
	default int keepRawMonths()
	{
		return 0;
	}

	@ConfigItem(
		keyName = "captureMode",
		name = "Capture unmapped ids",
		description = "Records the widget, chat, animation and object ids seen inside the "
			+ "boss area so they can be added to the boss spec. Makes log files much "
			+ "larger, so turn it off once a boss is mapped.",
		section = setupSection,
		position = 1,
		warning = "Capture mode writes every game id it sees inside the boss area into "
			+ "your log files, which makes them much larger. It is meant for a few runs "
			+ "while a boss is being set up, not for everyday play. Turn it on?"
	)
	default boolean captureMode()
	{
		return false;
	}
}
