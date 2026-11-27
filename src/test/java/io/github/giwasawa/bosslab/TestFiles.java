package io.github.giwasawa.bosslab;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Collectors;
import net.runelite.client.util.Filepath;

/**
 * Test-only bridges between a temporary folder and RuneLite's {@link Filepath}.
 *
 * <p>The plugin itself never touches {@code Filepath.Unchecked}: it is handed its
 * directory by the client. A test has no client, so it roots one by hand.
 */
public final class TestFiles
{
	private TestFiles()
	{
	}

	public static Filepath rooted(File dir)
	{
		return Filepath.Unchecked.getRooted(dir.toPath());
	}

	public static File file(Filepath fp)
	{
		return Filepath.Unchecked.getFile(fp);
	}

	/** The non-blank lines of a log file. */
	public static List<String> lines(Filepath fp) throws IOException
	{
		return Files.readAllLines(file(fp).toPath(), StandardCharsets.UTF_8).stream()
			.filter(s -> !s.trim().isEmpty())
			.collect(Collectors.toList());
	}
}
