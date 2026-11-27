package io.github.giwasawa.bosslab;

import com.google.gson.Gson;
import com.google.inject.Provides;
import io.github.giwasawa.bosslab.bosses.doom.DoomModule;
import io.github.giwasawa.bosslab.core.BossLabConfig;
import io.github.giwasawa.bosslab.core.BossLabPanel;
import io.github.giwasawa.bosslab.core.BossModule;
import io.github.giwasawa.bosslab.core.BossSpec;
import io.github.giwasawa.bosslab.core.InventoryTracker;
import io.github.giwasawa.bosslab.core.JsonlWriter;
import io.github.giwasawa.bosslab.core.RunRecorder;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import javax.inject.Named;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.client.RuneLite;
import net.runelite.client.RuneLiteProperties;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.ImageUtil;

/**
 * Boss Lab: records boss runs to local files for later analysis.
 *
 * <p>Data only. The plugin never helps during a fight. There is no overlay, no timer, no
 * counter, no cue, no prayer hint, no attack prediction and no highlighting. It adds no
 * menu entries, changes no menus, generates no input, automates nothing, and records
 * nothing about other players.
 *
 * <p>It makes no network requests of its own. Prices come from RuneLite's
 * {@code ItemManager}, a local lookup in the table RuneLite maintains by itself, so this
 * plugin adds zero requests to the wiki or anyone else however many players install it.
 *
 * <p>No personal data is ever written: no character name, account hash or id, email, IP,
 * chat from other players, other players' names, or any location outside the boss area.
 * Log files are named generically.
 *
 * <p>Event handlers copy small values only. File writes and gzip rotation run on
 * RuneLite's injected background executor, never on the client thread.
 */
@Slf4j
@PluginDescriptor(
	name = "Boss Lab",
	// Required before file i/o can move to RuneLite's Filepath utility, which the
	// Plugin Hub now expects. Changing it later would orphan a player's data folder.
	internalName = "boss-lab",
	description = "Records boss runs to local files for later analysis. Records only; "
		+ "shows nothing during a fight.",
	tags = {"boss", "log", "data", "doom", "mokhaiotl", "analytics"}
)
public class BossLabPlugin extends Plugin
{
	/** Folder under the RuneLite directory. Derived, never hard-coded per platform. */
	private static final String FOLDER = "osrs-boss-lab";
	private static final String VERSION = "0.1.0";

	@Inject
	private Client client;

	@Inject
	private BossLabConfig config;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private ScheduledExecutorService executor;

	@Inject
	private InventoryTracker tracker;

	@Inject
	private Gson gson;

	/**
	 * Whether the client is in developer mode.
	 *
	 * <p>Surfaced in the panel because its absence is otherwise silent: without it the
	 * client's own Jagex Accounts panel never loads, and nothing on screen says why.
	 */
	@Inject
	@Named("developerMode")
	private boolean developerMode;

	private final List<BossModule> modules = new ArrayList<>();
	private final List<RunRecorder> recorders = new ArrayList<>();
	private final List<JsonlWriter> writers = new ArrayList<>();

	private BossLabPanel panel;
	private NavigationButton navButton;

	private BossModule activeModule;
	private RunRecorder activeRecorder;

	private int lastPrayer = -1;
	private int runsToday;

	@Provides
	BossLabConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(BossLabConfig.class);
	}

	@Override
	protected void startUp()
	{
		File base = new File(RuneLite.RUNELITE_DIR, FOLDER);

		// One module per implemented boss. Adding a boss is adding to this list plus a
		// spec; nothing in core/ names a boss.
		register(new DoomModule(), base);

		panel = new BossLabPanel();
		BufferedImage icon = loadIcon();
		NavigationButton.NavigationButtonBuilder b = NavigationButton.builder()
			.tooltip("Boss Lab")
			.priority(7)
			.panel(panel);
		if (icon != null)
		{
			b.icon(icon);
		}
		navButton = b.build();
		clientToolbar.addNavigation(navButton);

		applyConfig();
		refreshCounts();
		updatePanel();

		// Logged once at startup, so the session log answers the question too.
		log.info("boss lab started: developer mode {}, launcher version {}",
			developerMode ? "on" : "OFF", RuneLiteProperties.getLauncherVersion());
		if (!developerMode)
		{
			log.warn("boss lab: developer mode is off. The client's Jagex Accounts "
				+ "panel will not appear, so a Jagex account cannot be used.");
		}
	}

	@Override
	protected void shutDown()
	{
		// A run still open when the plugin stops is not thrown away.
		for (RunRecorder r : recorders)
		{
			if (r.runOpen())
			{
				r.endRun("logout");
			}
		}
		clientToolbar.removeNavigation(navButton);
		modules.clear();
		recorders.clear();
		writers.clear();
		activeModule = null;
		activeRecorder = null;
		panel = null;
	}

	private void register(BossModule module, File base)
	{
		BossSpec spec;
		try
		{
			spec = BossSpec.load(gson, module.bossId());
		}
		catch (IOException e)
		{
			log.warn("boss lab: no spec for {}, skipping that boss", module.bossId(), e);
			return;
		}
		JsonlWriter writer = new JsonlWriter(base, module.bossId(), gson);
		RunRecorder recorder = new RunRecorder(client, tracker, spec, writer, executor,
			VERSION, written -> refreshCounts());
		modules.add(module);
		writers.add(writer);
		recorders.add(recorder);
		if (spec.pattern("delve_complete") != null && !spec.pattern("delve_complete").verified)
		{
			log.info("boss lab: {} has unverified chat patterns; run capture mode for a "
				+ "few runs to confirm them", spec.name);
		}
	}

	private void applyConfig()
	{
		for (RunRecorder r : recorders)
		{
			r.setCaptureMode(config.captureMode());
			r.setKeepMonths(config.keepRawMonths());
		}
	}

	// ---- events ------------------------------------------------------
	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.LOGIN_SCREEN || state == GameState.HOPPING)
		{
			for (RunRecorder r : recorders)
			{
				if (r.runOpen())
				{
					r.endRun("logout");
				}
			}
			activeModule = null;
			activeRecorder = null;
			lastPrayer = -1;
			updatePanel();
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (!config.loggingEnabled())
		{
			if (activeRecorder != null && activeRecorder.runOpen())
			{
				activeRecorder.endRun("unknown");
			}
			return;
		}

		Player local = client.getLocalPlayer();
		if (local == null)
		{
			return;
		}

		// Which boss, if any, the player is standing in. Nothing is recorded outside a
		// boss area, so no location elsewhere in the game is ever seen.
		BossModule found = null;
		net.runelite.api.WorldView view = client.getTopLevelWorldView();
		int[] regions = view == null ? new int[0] : view.getMapRegions();
		for (int i = 0; i < modules.size(); i++)
		{
			if (modules.get(i).isInArea(local.getWorldLocation(), regions))
			{
				found = modules.get(i);
				activeRecorder = recorders.get(i);
				break;
			}
		}

		if (found != activeModule)
		{
			if (activeModule != null && activeRecorder != null)
			{
				activeModule.onLeaveArea(activeRecorder);
				if (activeRecorder.runOpen())
				{
					activeRecorder.endRun("logout");
				}
			}
			activeModule = found;
			if (found != null)
			{
				found.onEnterArea(activeRecorder);
			}
			else
			{
				activeRecorder = null;
			}
			lastPrayer = -1;
			updatePanel();
		}

		if (activeModule == null || activeRecorder == null)
		{
			return;
		}

		trackPrayer();
		activeModule.onTick(activeRecorder);
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (!config.loggingEnabled())
		{
			return;
		}
		// Only messages from the game itself. Nothing another player says is ever read.
		switch (event.getType())
		{
			case GAMEMESSAGE:
			case SPAM:
			case MESBOX:
				break;
			default:
				return;
		}

		if (activeModule != null && activeRecorder != null)
		{
			activeModule.onChatMessage(event, activeRecorder);
			return;
		}

		// No module is active. A boss can be instanced, so its region id is not fixed
		// and a message may be the first sign the player is there. Offer it around; a
		// module that recognises its own boss latches on and takes over from here.
		for (int i = 0; i < modules.size(); i++)
		{
			if (modules.get(i).probeChat(event))
			{
				activeModule = modules.get(i);
				activeRecorder = recorders.get(i);
				lastPrayer = -1;
				activeModule.onEnterArea(activeRecorder);
				activeModule.onChatMessage(event, activeRecorder);
				updatePanel();
				return;
			}
		}
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		if (activeModule != null && activeRecorder != null && config.loggingEnabled())
		{
			activeModule.onWidgetLoaded(event, activeRecorder);
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (activeModule != null && activeRecorder != null && config.loggingEnabled())
		{
			activeModule.onVarbitChanged(event, activeRecorder);
		}
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		if (activeRecorder == null || !activeRecorder.runOpen())
		{
			return;
		}
		// Only damage to the local player, so nothing about anyone else is recorded.
		if (event.getActor() == client.getLocalPlayer())
		{
			activeRecorder.addDamageTaken(event.getHitsplat().getAmount());
		}
	}

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		if (activeModule == null || activeRecorder == null)
		{
			return;
		}
		if (event.getActor() == client.getLocalPlayer())
		{
			activeModule.onDeath(activeRecorder);
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		if (event.getSkill() == Skill.PRAYER)
		{
			// Levelling or a restore resets the baseline rather than reading as a spend.
			lastPrayer = client.getBoostedSkillLevel(Skill.PRAYER);
		}
	}

	private void trackPrayer()
	{
		int now = client.getBoostedSkillLevel(Skill.PRAYER);
		if (lastPrayer >= 0 && now < lastPrayer)
		{
			activeRecorder.addPrayerUsed(lastPrayer - now);
		}
		lastPrayer = now;
	}

	// ---- panel -------------------------------------------------------
	private void refreshCounts()
	{
		executor.execute(() -> {
			int total = 0;
			for (JsonlWriter w : writers)
			{
				total += w.countToday();
			}
			runsToday = total;
			updatePanel();
		});
	}

	private void updatePanel()
	{
		if (panel == null)
		{
			return;
		}
		int index = activeModule == null ? -1 : modules.indexOf(activeModule);
		JsonlWriter writer = index >= 0 ? writers.get(index)
			: (writers.isEmpty() ? null : writers.get(0));
		panel.setFolder(writer == null ? null : writer.directory());
		panel.update(
			config.loggingEnabled(),
			activeRecorder != null && activeRecorder.runOpen(),
			activeModule == null ? null : activeRecorder.spec().name,
			writer == null ? null : writer.currentFile().getName(),
			runsToday,
			config.captureMode(),
			developerMode,
			RuneLiteProperties.getLauncherVersion());
	}

	private BufferedImage loadIcon()
	{
		try
		{
			return ImageUtil.loadImageResource(BossLabPlugin.class, "panel-icon.png");
		}
		catch (RuntimeException e)
		{
			log.debug("boss lab: no panel icon, using the default");
			return null;
		}
	}
}
