package io.github.giwasawa.bosslab.core;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.io.File;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.LinkBrowser;

/**
 * The plugin's only user interface.
 *
 * <p>Deliberately almost empty. Section 2.1 is non-negotiable: this plugin never helps
 * during a fight. No overlay, no timer, no counter, no cue, no prediction, no
 * highlighting, no menu entry. It shows logging status and opens the log folder, in the
 * same spirit as RuneLite's own screenshot folder link.
 *
 * <p>No live combat statistics appear here, not even between runs, in version 1.
 */
public class BossLabPanel extends PluginPanel
{
	private final JLabel devMode = new JLabel();
	private final JLabel state = new JLabel();
	private final JLabel boss = new JLabel();
	private final JLabel file = new JLabel();
	private final JLabel today = new JLabel();
	private final JLabel capture = new JLabel();

	private File folder;

	public BossLabPanel()
	{
		setLayout(new BorderLayout(0, 8));
		setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

		JPanel rows = new JPanel(new GridLayout(0, 1, 0, 6));
		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		for (JLabel l : new JLabel[]{devMode, state, boss, file, today, capture})
		{
			rows.add(l);
		}

		JLabel note = new JLabel("<html><body style='width:170px'>"
			+ "Records runs to local files for later analysis. "
			+ "Nothing is shown during a fight and nothing is sent anywhere."
			+ "</body></html>");
		note.setForeground(ColorScheme.LIGHT_GRAY_COLOR);

		JButton open = new JButton("Open log folder");
		open.setToolTipText("Show the folder these logs are written to");
		open.addActionListener(e -> {
			if (folder != null)
			{
				if (!folder.exists())
				{
					folder.mkdirs();
				}
				LinkBrowser.open(folder.toString());
			}
		});
		open.setPreferredSize(new Dimension(0, 30));

		JPanel top = new JPanel(new BorderLayout(0, 8));
		top.setBackground(ColorScheme.DARK_GRAY_COLOR);
		top.add(rows, BorderLayout.NORTH);
		top.add(note, BorderLayout.CENTER);

		add(top, BorderLayout.NORTH);
		add(open, BorderLayout.CENTER);
	}

	public void setFolder(File folder)
	{
		this.folder = folder;
	}

	/** Called from any thread; hops to the Swing thread itself. */
	public void update(boolean enabled, boolean recording, String bossName,
					   String currentFile, int runsToday, boolean capturing,
					   boolean developerMode, String launcherVersion)
	{
		SwingUtilities.invokeLater(() -> {
			// Shown because a dev-mode login problem is otherwise invisible: without
			// developer mode the client's own Jagex Accounts panel never appears, and
			// there is nothing on screen to say why.
			if (developerMode)
			{
				devMode.setText("Developer mode: on");
				devMode.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
			}
			else
			{
				devMode.setText("<html>Developer mode: <b>off</b><br>"
					+ (launcherVersion == null
						? "pass --developer-mode to the client"
						: "started by a launcher (" + launcherVersion + "),<br>"
							+ "which disables it")
					+ "</html>");
				devMode.setForeground(ColorScheme.PROGRESS_ERROR_COLOR);
			}
			state.setText(!enabled ? "Logging: off"
				: recording ? "Logging: recording a run" : "Logging: on, waiting");
			boss.setText("Boss: " + (bossName == null ? "none in range" : bossName));
			file.setText("File: " + (currentFile == null ? "-" : currentFile));
			today.setText("Runs logged today: " + runsToday);
			capture.setText(capturing ? "Capture mode: on" : "");
			capture.setForeground(capturing ? ColorScheme.PROGRESS_INPROGRESS_COLOR
				: ColorScheme.LIGHT_GRAY_COLOR);
		});
	}
}
