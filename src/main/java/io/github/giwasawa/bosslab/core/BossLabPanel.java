package io.github.giwasawa.bosslab.core;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.util.Filepath;

/**
 * The plugin's only user interface.
 *
 * <p>Deliberately almost empty. Section 2.1 is non-negotiable: this plugin never helps
 * during a fight. No overlay, no timer, no counter, no cue, no prediction, no
 * highlighting, no menu entry. It shows logging status and where the log folder is, with a
 * button that copies that path. It does not open the folder: Plugin Hub plugins may not
 * start other programs, and a file manager is one.
 *
 * <p>No live combat statistics appear here, not even between runs, in version 1.
 */
public class BossLabPanel extends PluginPanel
{
	private final JLabel state = new JLabel();
	private final JLabel boss = new JLabel();
	private final JLabel file = new JLabel();
	private final JLabel today = new JLabel();
	private final JLabel capture = new JLabel();

	private final JTextArea path = new JTextArea();

	public BossLabPanel()
	{
		setLayout(new BorderLayout(0, 8));
		setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

		JPanel rows = new JPanel(new GridLayout(0, 1, 0, 6));
		rows.setBackground(ColorScheme.DARK_GRAY_COLOR);
		for (JLabel l : new JLabel[]{state, boss, file, today, capture})
		{
			rows.add(l);
		}

		JLabel note = new JLabel("<html><body style='width:170px'>"
			+ "Records runs to local files for later analysis. "
			+ "Nothing is shown during a fight and nothing is sent anywhere."
			+ "</body></html>");
		note.setForeground(ColorScheme.LIGHT_GRAY_COLOR);

		path.setEditable(false);
		path.setLineWrap(true);
		path.setWrapStyleWord(false);
		path.setFont(note.getFont());
		path.setBackground(ColorScheme.DARKER_GRAY_COLOR);
		path.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		path.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));
		path.setToolTipText("The folder these logs are written to");

		// Plugins may not start other programs, which is what opening a file manager
		// is. So the folder is shown, and can be copied, instead of opened.
		JButton copy = new JButton("Copy folder path");
		copy.setToolTipText("Copy the log folder's path, to paste into Explorer or Finder");
		copy.addActionListener(e -> {
			String text = path.getText();
			if (!text.isEmpty())
			{
				Toolkit.getDefaultToolkit().getSystemClipboard()
					.setContents(new StringSelection(text), null);
			}
		});
		copy.setPreferredSize(new Dimension(0, 30));

		JPanel where = new JPanel(new BorderLayout(0, 6));
		where.setBackground(ColorScheme.DARK_GRAY_COLOR);
		where.add(path, BorderLayout.NORTH);
		where.add(copy, BorderLayout.CENTER);

		JPanel top = new JPanel(new BorderLayout(0, 8));
		top.setBackground(ColorScheme.DARK_GRAY_COLOR);
		top.add(rows, BorderLayout.NORTH);
		top.add(note, BorderLayout.CENTER);

		add(top, BorderLayout.NORTH);
		add(where, BorderLayout.CENTER);
	}

	/** Called from any thread; hops to the Swing thread itself. */
	public void setFolder(Filepath folder)
	{
		String text = folder == null ? "" : folder.toString();
		SwingUtilities.invokeLater(() -> {
			if (!text.equals(path.getText()))
			{
				path.setText(text);
			}
		});
	}

	/** Called from any thread; hops to the Swing thread itself. */
	public void update(boolean enabled, boolean recording, String bossName,
					   String currentFile, int runsToday, boolean capturing)
	{
		SwingUtilities.invokeLater(() -> {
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
