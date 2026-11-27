package io.github.giwasawa.bosslab;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

/**
 * Launches RuneLite in developer mode with this plugin loaded.
 *
 * <p>This is what scripts/run-dev.bat on the Windows PC and scripts/run-dev.sh on the
 * Mac start, through the Gradle {@code run} task. Official RuneLite developer mode only;
 * never a modified client.
 */
public class BossLabPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(BossLabPlugin.class);
		RuneLite.main(args);
	}
}
