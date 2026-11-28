package io.github.giwasawa.bosslab;

import com.google.gson.Gson;
import java.time.temporal.ChronoUnit;
import java.time.Instant;
import com.google.gson.JsonObject;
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
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.HitsplatID;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.WorldView;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.ScriptPreFired;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetClosed;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.Filepath;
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
	// Names the plugin's data directory, .runelite/plugin-data/boss-lab. Changing it
	// later would orphan a player's logs.
	internalName = "boss-lab",
	description = "Records boss runs to local files for later analysis. Records only; "
		+ "shows nothing during a fight.",
	tags = {"boss", "log", "data", "doom", "mokhaiotl", "analytics"}
)
public class BossLabPlugin extends Plugin
{
	private static final String VERSION = "0.3.1";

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

	private final List<BossModule> modules = new ArrayList<>();
	private final List<RunRecorder> recorders = new ArrayList<>();
	private final List<JsonlWriter> writers = new ArrayList<>();

	private volatile BossLabPanel panel;
	private NavigationButton navButton;

	/** Set together, on the client thread. Read by the panel refresh from elsewhere. */
	private volatile int activeIndex = -1;
	private BossModule activeModule;
	private RunRecorder activeRecorder;

	private int lastPrayer = -1;
	private volatile int runsToday;

	@Provides
	BossLabConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(BossLabConfig.class);
	}

	@Override
	protected void startUp() throws IOException
	{
		// The directory RuneLite gives this plugin. Everything written goes under it,
		// through a path type that cannot reach anywhere else.
		Filepath base = getPluginDirectory();

		// One module per implemented boss. Adding a boss is adding to this list plus a
		// spec; nothing in core/ names a boss.
		register(new DoomModule(), base);

		panel = new BossLabPanel(this::exportRuns);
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
		updatePanel();

		// Housekeeping that should not wait for the first run of a session: a month
		// that ended while the client was closed still needs compressing.
		final int keep = config.keepRawMonths();
		final List<JsonlWriter> all = new ArrayList<>(writers);
		executor.execute(() -> {
			for (JsonlWriter w : all)
			{
				w.rotate();
				w.prune(keep);
			}
		});
		refreshCounts();
	}

	@Override
	protected void shutDown()
	{
		// A run still open when the plugin stops is not thrown away.
		endOpenRuns("logout");
		clientToolbar.removeNavigation(navButton);
		navButton = null;
		modules.clear();
		recorders.clear();
		writers.clear();
		deactivate();
		panel = null;
	}

	private void register(BossModule module, Filepath base)
	{
		BossSpec spec;
		try
		{
			spec = BossSpec.load(gson, module.bossId());
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("boss lab: no usable spec for {}, skipping that boss", module.bossId(), e);
			return;
		}
		JsonlWriter writer = new JsonlWriter(base, module.bossId(), gson);
		RunRecorder recorder = new RunRecorder(client, tracker, spec, writer, executor,
			VERSION, written -> refreshCounts());
		modules.add(module);
		writers.add(writer);
		recorders.add(recorder);
	}

	private void applyConfig()
	{
		for (RunRecorder r : recorders)
		{
			r.setCaptureMode(config.captureMode());
			r.setKeepMonths(config.keepRawMonths());
		}
	}

	private void endOpenRuns(String outcome)
	{
		for (RunRecorder r : recorders)
		{
			if (r.runOpen())
			{
				r.endRun(outcome);
			}
		}
	}

	// ---- which boss is active ----------------------------------------
	private void activate(int index)
	{
		activeModule = modules.get(index);
		activeRecorder = recorders.get(index);
		activeIndex = index;
		lastPrayer = client.getBoostedSkillLevel(Skill.PRAYER);
		activeModule.onEnterArea(activeRecorder);
		updatePanel();
	}

	private void deactivate()
	{
		activeModule = null;
		activeRecorder = null;
		activeIndex = -1;
		lastPrayer = -1;
	}

	private boolean active()
	{
		return activeModule != null && activeRecorder != null && config.loggingEnabled();
	}

	// ---- events ------------------------------------------------------
	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (!BossLabConfig.GROUP.equals(event.getGroup()))
		{
			return;
		}
		// Without this a setting only took effect after a restart, so capture mode
		// could be switched on for a session and record nothing.
		applyConfig();
		updatePanel();
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.LOGIN_SCREEN || state == GameState.HOPPING)
		{
			endOpenRuns("logout");
			if (activeModule != null)
			{
				activeModule.onLeaveArea(activeRecorder);
			}
			deactivate();
			updatePanel();
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		if (!config.loggingEnabled())
		{
			if (activeModule != null)
			{
				// Switched off part-way: what was recorded so far is still written.
				endOpenRuns("unknown");
				activeModule.onLeaveArea(activeRecorder);
				deactivate();
				updatePanel();
			}
			return;
		}

		Player local = client.getLocalPlayer();
		if (local == null)
		{
			return;
		}

		if (activeModule == null)
		{
			// A boss with a fixed location is found by where the player stands. Nothing
			// is recorded outside a boss area, so no location elsewhere is ever kept.
			WorldView view = client.getTopLevelWorldView();
			int[] regions = view == null ? new int[0] : view.getMapRegions();
			for (int i = 0; i < modules.size(); i++)
			{
				if (modules.get(i).isInArea(local.getWorldLocation(), regions))
				{
					activate(i);
					break;
				}
			}
			if (activeModule == null)
			{
				return;
			}
		}

		activeModule.onTick(activeRecorder);

		WorldView view = client.getTopLevelWorldView();
		int[] regions = view == null ? new int[0] : view.getMapRegions();
		if (!activeModule.isInArea(local.getWorldLocation(), regions))
		{
			activeModule.onLeaveArea(activeRecorder);
			if (activeRecorder.runOpen())
			{
				activeRecorder.endRun("unknown");
			}
			deactivate();
			updatePanel();
		}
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

		// A boss can be instanced, so its region is not fixed and a message may be the
		// first sign the player is there. A module that recognises its own boss
		// latches on and takes over from here.
		if (activeModule == null)
		{
			for (int i = 0; i < modules.size(); i++)
			{
				if (modules.get(i).probeChat(event))
				{
					activate(i);
					break;
				}
			}
		}
		if (activeModule != null)
		{
			activeModule.onChatMessage(event, activeRecorder);
		}
	}

	@Subscribe
	public void onNpcSpawned(NpcSpawned event)
	{
		if (!config.loggingEnabled())
		{
			return;
		}
		// Only the id is looked at, to recognise a boss. Nothing else about the NPC.
		int id = event.getNpc().getId();
		if (activeModule == null)
		{
			for (int i = 0; i < modules.size(); i++)
			{
				if (modules.get(i).probeNpc(id, recorders.get(i)))
				{
					activate(i);
					break;
				}
			}
		}
		if (activeModule != null)
		{
			activeModule.onNpcSpawned(id, activeRecorder);
		}
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		if (!config.loggingEnabled())
		{
			return;
		}
		if (activeModule == null)
		{
			for (int i = 0; i < modules.size(); i++)
			{
				if (modules.get(i).probeWidget(event.getGroupId(), recorders.get(i)))
				{
					activate(i);
					break;
				}
			}
		}
		if (activeModule != null)
		{
			activeModule.onWidgetLoaded(event, activeRecorder);
		}
	}

	@Subscribe
	public void onWidgetClosed(WidgetClosed event)
	{
		// An interface that is closed only to be rebuilt at once has not gone anywhere.
		if (active() && event.isUnload())
		{
			activeModule.onWidgetClosed(event.getGroupId(), activeRecorder);
		}
	}

	@Subscribe
	public void onScriptPreFired(ScriptPreFired event)
	{
		// Fires constantly, so this must stay a null check and one comparison.
		if (activeModule != null)
		{
			activeModule.onScript(event.getScriptId(), activeRecorder);
		}
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		// Only a boss's own loot pile is of interest, and the module decides that from
		// the container id. The player's inventory is read when a boundary closes.
		if (active() && event.getItemContainer() != null)
		{
			activeModule.onItemContainer(event.getContainerId(),
				event.getItemContainer().getItems(), activeRecorder);
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (active())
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
		// A heal arrives as a hitsplat too, and is not damage.
		if (event.getActor() == client.getLocalPlayer()
			&& event.getHitsplat().getHitsplatType() != HitsplatID.HEAL)
		{
			activeRecorder.addDamageTaken(event.getHitsplat().getAmount());
		}
	}

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		if (active() && event.getActor() == client.getLocalPlayer())
		{
			activeModule.onDeath(activeRecorder);
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		if (event.getSkill() != Skill.PRAYER)
		{
			return;
		}
		// Prayer points draining is the boosted level falling. A rise is a restore or
		// a level, and only moves the baseline.
		int now = event.getBoostedLevel();
		if (lastPrayer >= 0 && now < lastPrayer
			&& activeRecorder != null && activeRecorder.runOpen())
		{
			activeRecorder.addPrayerUsed(lastPrayer - now);
		}
		lastPrayer = now;
	}

	// ---- panel -------------------------------------------------------
	private void refreshCounts()
	{
		final List<JsonlWriter> all = new ArrayList<>(writers);
		executor.execute(() -> {
			int total = 0;
			for (JsonlWriter w : all)
			{
				total += w.countToday();
			}
			runsToday = total;
			updatePanel();
		});
	}

	/**
	 * Gather every logged run for the panel's "Copy run data" button.
	 *
	 * <p>The first line says what the text is; every line after it is a run exactly as
	 * it sits on disk. Reading the files happens on the background executor, and the
	 * panel puts the result on the clipboard. Nothing is sent anywhere.
	 */
	private void exportRuns()
	{
		final List<JsonlWriter> all = new ArrayList<>(writers);
		executor.execute(() -> {
			StringBuilder runs = new StringBuilder();
			int count = 0;
			for (JsonlWriter w : all)
			{
				count += w.exportTo(runs);
			}
			JsonObject header = new JsonObject();
			header.addProperty("boss_lab_export", 1);
			header.addProperty("plugin_version", VERSION);
			header.addProperty("exported_at", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
			header.addProperty("runs", count);
			BossLabPanel p = panel;
			if (p != null)
			{
				p.copyExport(count == 0 ? null : gson.toJson(header) + "\n" + runs, count);
			}
		});
	}

	/** Safe from any thread: it reads only snapshots and the panel hops to Swing itself. */
	private void updatePanel()
	{
		BossLabPanel p = panel;
		if (p == null)
		{
			return;
		}
		int index = activeIndex;
		JsonlWriter writer = null;
		RunRecorder recorder = null;
		try
		{
			if (index >= 0)
			{
				writer = writers.get(index);
				recorder = recorders.get(index);
			}
			else if (!writers.isEmpty())
			{
				writer = writers.get(0);
			}
		}
		catch (RuntimeException e)
		{
			// The plugin was shut down between the two reads. Nothing to show.
			return;
		}
		p.setFolder(writer == null ? null : writer.directory());
		p.update(
			config.loggingEnabled(),
			recorder != null && recorder.runOpen(),
			recorder == null ? null : recorder.spec().name,
			writer == null ? null : writer.currentFile().getFileName(),
			runsToday,
			config.captureMode());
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
